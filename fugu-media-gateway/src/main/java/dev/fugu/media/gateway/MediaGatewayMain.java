package dev.fugu.media.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.media.MediaGrant;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * External MediaGateway (S9). Paper never hosts this; binaries stay out of plugin channels.
 * Discord posting uses webhook from the gateway process only (no BotToken on Paper).
 */
public final class MediaGatewayMain {
    public static void main(String[] args) throws Exception {
        int port = 8787;
        String inlineSecret = null;
        Path secretFile = null;
        boolean production = false;
        String deploymentId = "deploy-s3-paper-26.2-87";
        long ttl = 120;
        long assetTtl = 3600;
        int maxBytes = InspectService.DEFAULT_MAX_BYTES;
        long maxTotalBytes = 256L * 1024L * 1024L;
        long maxSubjectBytes = 32L * 1024L * 1024L;
        boolean allowAnonymousToken = false;
        boolean allowDevSecret = false;
        Path packRoot = Path.of("packs");
        Path emojiFixtureDir = null;
        String webhookUrl = System.getenv("FUGU_DISCORD_WEBHOOK");
        Path webhookFile = Path.of("discord-webhook.url");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--secret" -> inlineSecret = args[++i];
                case "--secret-file" -> secretFile = Path.of(args[++i]);
                case "--production" -> production = true;
                case "--deployment-id" -> deploymentId = args[++i];
                case "--ttl-seconds" -> ttl = Long.parseLong(args[++i]);
                case "--asset-ttl-seconds" -> assetTtl = Long.parseLong(args[++i]);
                case "--max-bytes" -> maxBytes = Integer.parseInt(args[++i]);
                case "--max-total-bytes" -> maxTotalBytes = Long.parseLong(args[++i]);
                case "--max-subject-bytes" -> maxSubjectBytes = Long.parseLong(args[++i]);
                case "--allow-anonymous-token" -> allowAnonymousToken = true;
                case "--allow-dev-secret" -> allowDevSecret = true;
                case "--pack-root" -> packRoot = Path.of(args[++i]);
                case "--emoji-fixture-dir" -> emojiFixtureDir = Path.of(args[++i]);
                case "--discord-webhook-url" -> webhookUrl = args[++i];
                case "--discord-webhook-file" -> webhookFile = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("unknown arg");
            }
        }
        GatewaySecret.Decision secretDecision =
                GatewaySecret.resolve(production, inlineSecret, secretFile, allowDevSecret);
        if (!secretDecision.ok()) {
            System.err.println("MediaGateway refused to start: " + secretDecision.code());
            System.exit(1);
            throw new IllegalStateException(secretDecision.code());
        }
        if ((webhookUrl == null || webhookUrl.isBlank())
                && java.nio.file.Files.isRegularFile(webhookFile)) {
            webhookUrl = java.nio.file.Files.readString(webhookFile).trim();
        }
        if (secretDecision.warning() != null) {
            System.err.println(secretDecision.warning());
        }
        if (production && allowAnonymousToken) {
            System.err.println("MediaGateway refused: --allow-anonymous-token is not allowed with --production");
            System.exit(1);
            return;
        }
        Optional<String> fixtureErr = validateEmojiFixtureDir(production, emojiFixtureDir);
        if (fixtureErr.isPresent()) {
            System.err.println("MediaGateway refused: " + fixtureErr.get());
            System.exit(1);
            return;
        }
        final boolean anonymousTokensAllowed = allowAnonymousToken;
        final String controlSecret = secretDecision.secret();
        String secret = controlSecret;
        TokenService tokens = new TokenService(secret, deploymentId, ttl);
        TokenRateGate tokenGate = new TokenRateGate(10, 60_000L);
        TokenRateGate uploadGate = new TokenRateGate(20, 60_000L);
        TokenRateGate discordPostGate = new TokenRateGate(10, 10_000L);
        TokenRateGate grantUseGate = new TokenRateGate(8, 600_000L);
        final int maxBody = maxBytes;
        InspectService inspect = new InspectService(maxBody);
        Path assetRoot = Path.of("media-assets");
        AssetStore assets =
                new AssetStore(
                        assetRoot,
                        assetTtl,
                        () -> System.currentTimeMillis() / 1000L,
                        maxTotalBytes,
                        maxSubjectBytes);
        Path packs = packRoot.toAbsolutePath().normalize();
        EmojiCatalogStore emojiCatalog = new EmojiCatalogStore();
        EmojiProxyService emojiProxy =
                new EmojiProxyService(emojiCatalog, assetRoot.resolve("emoji-cache"), emojiFixtureDir);
        TokenRateGate emojiRateGate = new TokenRateGate(120, 10_000L);
        Semaphore emojiConcurrencyGate = new Semaphore(8);
        DiscordWebhookPoster discord = new DiscordWebhookPoster(webhookUrl == null ? "" : webhookUrl);
        ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fugu-media-ttl-sweeper");
            t.setDaemon(true);
            return t;
        });
        sweeper.scheduleAtFixedRate(
                () -> {
                    try {
                        int n = assets.purgeExpired();
                        if (n > 0) {
                            System.out.println("asset TTL purged=" + n);
                        }
                    } catch (Exception ex) {
                        System.err.println("asset TTL purge failed: " + ex.getMessage());
                    }
                },
                Math.min(30, Math.max(5, assetTtl / 4)),
                Math.min(30, Math.max(5, assetTtl / 4)),
                TimeUnit.SECONDS);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext(
                "/health",
                ex ->
                        writeJson(
                                ex,
                                200,
                                "{\"ok\":true,\"service\":\"MediaGateway\",\"discord\":"
                                        + discord.enabled()
                                        + ",\"assetTtlSec\":"
                                        + assets.assetTtlSeconds()
                                        + ",\"assets\":"
                                        + assets.liveCount()
                                        + ",\"liveBytes\":"
                                        + assets.liveBytes()
                                        + ",\"maxTotalBytes\":"
                                        + assets.maxTotalBytes()
                                        + ",\"maxSubjectBytes\":"
                                        + assets.maxSubjectBytes()
                                        + ",\"emojis\":"
                                        + emojiCatalog.size()
                                        + "}"));
        server.createContext("/packs/", ex -> servePack(ex, packs));
        String dep = deploymentId;
        server.createContext(
                "/v1/token",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    Headers headers = ex.getRequestHeaders();
                    String control = headers.getFirst("X-Fugu-Media-Secret");
                    String auth = headers.getFirst("Authorization");
                    String sub;
                    if (secretMatches(control, controlSecret)) {
                        String body = readSmallJsonOrNull(ex);
                        if (body == null) {
                            writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                            return;
                        }
                        sub = TokenService.extractString(body.isBlank() ? "{\"sub\":\"\"}" : body, "sub");
                    } else if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        String grant = auth.substring(7).trim();
                        MediaGrant.Parsed parsed =
                                MediaGrant.parse(
                                        controlSecret,
                                        grant,
                                        dep,
                                        Instant.now().getEpochSecond());
                        if (parsed.error().isPresent()) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_GRANT\"}");
                            return;
                        }
                        String drained = readSmallJsonOrNull(ex);
                        if (drained == null) {
                            writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                            return;
                        }
                        MediaGrant.Claims claims = parsed.claims().orElseThrow();
                        if (!grantUseGate.allow(claims.jti(), System.currentTimeMillis())) {
                            writeJson(ex, 429, "{\"ok\":false,\"code\":\"GRANT_REPLAY\"}");
                            return;
                        }
                        sub = claims.subject();
                    } else if (anonymousTokensAllowed) {
                        String body = readSmallJsonOrNull(ex);
                        if (body == null) {
                            writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                            return;
                        }
                        sub = TokenService.extractString(body.isBlank() ? "{\"sub\":\"\"}" : body, "sub");
                    } else {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_AUTH\"}");
                        return;
                    }
                    String canonicalSub = GatewayActions.canonicalUuid(sub);
                    if (canonicalSub == null) {
                        writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_SUB\"}");
                        return;
                    }
                    if (!tokenGate.allow(canonicalSub, System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    String token = tokens.issue(canonicalSub, "media-upload");
                    writeJson(
                            ex,
                            200,
                            "{\"ok\":true,\"token\":\""
                                    + token
                                    + "\",\"aud\":\"media-upload\",\"dep\":\""
                                    + dep
                                    + "\"}");
                });
        server.createContext(
                "/v1/token/validate",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    if (!secretMatches(
                            ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret"),
                            controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String body = readSmallJsonOrNull(ex);
                    if (body == null) {
                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                        return;
                    }
                    String token = TokenService.extractString(body, "token");
                    Optional<String> err = tokens.validate(token, "media-upload", dep);
                    if (err.isPresent()) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"" + err.get() + "\"}");
                    } else {
                        writeJson(ex, 200, "{\"ok\":true}");
                    }
                });
        server.createContext(
                "/v1/inspect",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    Headers headers = ex.getRequestHeaders();
                    String control = headers.getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(control, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String ctype = headers.getFirst("Content-Type");
                    byte[] raw = readLimited(ex.getRequestBody(), maxBody + 1);
                    InspectService.Result result = inspect.inspect(raw, ctype);
                    int status = result.ok() ? 200 : 400;
                    writeJson(
                            ex,
                            status,
                            "{\"ok\":"
                                    + result.ok()
                                    + ",\"code\":\""
                                    + result.code()
                                    + "\",\"detail\":\""
                                    + escape(result.detail())
                                    + "\"}");
                });
        server.createContext(
                "/v1/upload",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String length = ex.getRequestHeaders().getFirst("Content-Length");
                    if (length != null) {
                        try {
                            if (Long.parseLong(length) > maxBody) {
                                writeJson(ex, 413, "{\"ok\":false,\"code\":\"OVERSIZED\"}");
                                return;
                            }
                        } catch (NumberFormatException ignored) {
                            // Let the body reader handle a malformed length.
                        }
                    }
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
                        return;
                    }
                    String token = auth.substring(7).trim();
                    TokenService.ParsedToken parsed = tokens.parse(token, "media-upload", dep);
                    if (parsed.error().isPresent()) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"" + parsed.error().get() + "\"}");
                        return;
                    }
                    TokenService.Claims claims = parsed.claims().orElseThrow();
                    if (!uploadGate.allow(claims.subject(), System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    if (!assets.consumeJti(claims.jti())) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"TOKEN_REPLAY\"}");
                        return;
                    }
                    String ctype = ex.getRequestHeaders().getFirst("Content-Type");
                    byte[] raw = readLimited(ex.getRequestBody(), maxBody + 1);
                    InspectService.Result result = inspect.inspect(raw, ctype);
                    if (!result.ok()) {
                        int status = "OVERSIZED".equals(result.code()) ? 413 : 400;
                        writeJson(
                                ex,
                                status,
                                "{\"ok\":false,\"code\":\""
                                        + result.code()
                                        + "\",\"detail\":\""
                                        + escape(result.detail())
                                        + "\"}");
                        return;
                    }
                    String mime = result.detail().split(" ", 2)[0];
                    try {
                        AssetStore.AssetMeta meta = assets.put(raw, mime, claims.subject());
                        writeJson(
                                ex,
                                200,
                                "{\"ok\":true,\"assetId\":\""
                                        + meta.assetId()
                                        + "\",\"mime\":\""
                                        + meta.mime()
                                        + "\",\"bytes\":"
                                        + meta.bytes()
                                        + ",\"expires\":"
                                        + meta.expiresEpochSec()
                                        + "}");
                    } catch (AssetStore.QuotaExceededException quota) {
                        writeJson(ex, 507, "{\"ok\":false,\"code\":\"QUOTA\"}");
                    } catch (IOException ioe) {
                        writeJson(ex, 500, "{\"ok\":false,\"code\":\"STORE_FAIL\"}");
                    }
                });
        server.createContext(
                "/v1/assets/",
                ex -> {
                    String path = ex.getRequestURI().getPath();
                    String[] parts = path.split("/");
                    // /v1/assets/{id}/meta  or  /v1/assets/{id}
                    if (parts.length < 4) {
                        writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                        return;
                    }
                    String id = parts[3];
                    boolean metaPath = parts.length >= 5 && "meta".equals(parts[4]);
                    boolean bytesPath = parts.length >= 5 && "bytes".equals(parts[4]);
                    boolean readTokenPath = parts.length >= 5 && "read-token".equals(parts[4]);
                    String method = ex.getRequestMethod();
                    if ("GET".equalsIgnoreCase(method) && bytesPath) {
                        String auth = ex.getRequestHeaders().getFirst("Authorization");
                        String accept = ex.getRequestHeaders().getFirst("Accept");
                        int maxEdge = 0;
                        String query = ex.getRequestURI().getRawQuery();
                        if (query != null) {
                            for (String part : query.split("&")) {
                                if (!part.startsWith("maxEdge=")) {
                                    continue;
                                }
                                try {
                                    maxEdge = Integer.parseInt(part.substring("maxEdge=".length()));
                                } catch (NumberFormatException ex2) {
                                    writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_MAX_EDGE\"}");
                                    return;
                                }
                                if (maxEdge < 64 || maxEdge > 2048) {
                                    writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_MAX_EDGE\"}");
                                    return;
                                }
                            }
                        }
                        GatewayActions.Reply reply =
                                GatewayActions.previewBytes(
                                        tokens, assets, dep, id, auth, accept, maxEdge);
                        writeReply(ex, reply);
                        return;
                    }
                    if ("POST".equalsIgnoreCase(method) && readTokenPath) {
                        String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                        if (!secretMatches(hdr, controlSecret)) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                            return;
                        }
                        String req = readSmallJson(ex);
                        String sub = TokenService.extractString(req, "sub");
                        GatewayActions.Reply reply = GatewayActions.readToken(tokens, assets, id, sub);
                        writeReply(ex, reply);
                        return;
                    }
                    if ("GET".equalsIgnoreCase(method) && metaPath) {
                        Optional<AssetStore.GoneReason> gone = assets.goneReason(id);
                        if (gone.isPresent()) {
                            writeJson(
                                    ex,
                                    410,
                                    "{\"ok\":false,\"code\":\"ASSET_"
                                            + gone.get().name()
                                            + "\",\"assetId\":\""
                                            + id
                                            + "\"}");
                            return;
                        }
                        Optional<AssetStore.AssetMeta> meta = assets.get(id);
                        if (meta.isEmpty()) {
                            writeJson(ex, 404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
                            return;
                        }
                        AssetStore.AssetMeta m = meta.get();
                        boolean trusted =
                                secretMatches(
                                        ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret"),
                                        controlSecret);
                        StringBuilder json =
                                new StringBuilder(
                                        "{\"ok\":true,\"assetId\":\""
                                                + m.assetId()
                                                + "\",\"mime\":\""
                                                + m.mime()
                                                + "\",\"bytes\":"
                                                + m.bytes());
                        if (trusted) {
                            json.append(",\"sub\":\"")
                                    .append(escape(m.subject()))
                                    .append("\",\"expires\":")
                                    .append(m.expiresEpochSec());
                        }
                        json.append('}');
                        writeJson(ex, 200, json.toString());
                        return;
                    }
                    if ("DELETE".equalsIgnoreCase(method) && !metaPath && parts.length == 4) {
                        String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                        if (!secretMatches(hdr, controlSecret)) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                            return;
                        }
                        String canonicalId = GatewayActions.canonicalUuid(id);
                        if (canonicalId == null) {
                            writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_ASSET\"}");
                            return;
                        }
                        id = canonicalId;
                        try {
                            boolean deleted = assets.delete(id);
                            if (!deleted) {
                                Optional<AssetStore.GoneReason> gone = assets.goneReason(id);
                                if (gone.isPresent()) {
                                    writeJson(
                                            ex,
                                            410,
                                            "{\"ok\":false,\"code\":\"ASSET_"
                                                    + gone.get().name()
                                                    + "\",\"assetId\":\""
                                                    + id
                                                    + "\"}");
                                } else {
                                    writeJson(ex, 404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
                                }
                                return;
                            }
                            writeJson(
                                    ex,
                                    200,
                                    "{\"ok\":true,\"assetId\":\""
                                            + id
                                            + "\",\"deleted\":true,\"tombstone\":\"DELETED\"}");
                        } catch (IOException ioe) {
                            writeJson(ex, 500, "{\"ok\":false,\"code\":\"DELETE_FAIL\"}");
                        }
                        return;
                    }
                    writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                });
        server.createContext(
                "/v1/discord/import",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(hdr, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String req = readSmallJson(ex);
                    String url = TokenService.extractString(req, "url");
                    String sub = TokenService.extractString(req, "sub");
                    GatewayActions.Reply reply =
                            GatewayActions.importUrl(
                                    tokens,
                                    assets,
                                    inspect,
                                    url,
                                    sub,
                                    DiscordCdnFetcher.http(3000, 15000, maxBody),
                                    maxBody);
                    writeReply(ex, reply);
                });
        server.createContext(
                "/v1/emoji/catalog",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(hdr, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String length = ex.getRequestHeaders().getFirst("Content-Length");
                    if (length != null) {
                        try {
                            if (Long.parseLong(length) > EmojiProxyService.MAX_CATALOG_BYTES) {
                                writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                                return;
                            }
                        } catch (NumberFormatException ignored) {
                            // Let the body reader handle a malformed length.
                        }
                    }
                    byte[] raw = readLimited(ex.getRequestBody(), EmojiProxyService.MAX_CATALOG_BYTES + 1);
                    writeEmojiReply(ex, emojiProxy.handleCatalog(raw));
                });
        server.createContext(
                "/v1/emoji/",
                ex -> {
                    if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
                        return;
                    }
                    String grant = auth.substring(7).trim();
                    MediaGrant.Parsed parsed =
                            MediaGrant.parse(
                                    controlSecret, grant, dep, Instant.now().getEpochSecond());
                    if (parsed.error().isPresent()) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_GRANT\"}");
                        return;
                    }
                    MediaGrant.Claims claims = parsed.claims().orElseThrow();
                    if (!emojiRateGate.allow(claims.subject(), System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    if (!emojiConcurrencyGate.tryAcquire()) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
                        return;
                    }
                    try {
                        String path = ex.getRequestURI().getPath();
                        String id = path.startsWith("/v1/emoji/") ? path.substring("/v1/emoji/".length()) : "";
                        Boolean animParam = null;
                        String query = ex.getRequestURI().getRawQuery();
                        if (query != null) {
                            for (String part : query.split("&")) {
                                if (!part.startsWith("anim=")) {
                                    continue;
                                }
                                String val = part.substring("anim=".length());
                                if ("1".equals(val)) {
                                    animParam = Boolean.TRUE;
                                } else if ("0".equals(val)) {
                                    animParam = Boolean.FALSE;
                                } else {
                                    writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_PARAM\"}");
                                    return;
                                }
                            }
                        }
                        String accept = ex.getRequestHeaders().getFirst("Accept");
                        String ifNoneMatch = ex.getRequestHeaders().getFirst("If-None-Match");
                        writeEmojiReply(ex, emojiProxy.handleGet(id, animParam, accept, ifNoneMatch));
                    } finally {
                        emojiConcurrencyGate.release();
                    }
                });
        server.createContext(
                "/v1/discord/post",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(hdr, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    if (!discordPostGate.allow("post", System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    if (!discord.enabled()) {
                        writeJson(ex, 503, "{\"ok\":false,\"code\":\"DISCORD_DISABLED\"}");
                        return;
                    }
                    String req = readSmallJsonOrNull(ex);
                    if (req == null) {
                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                        return;
                    }
                    String assetId = TokenService.extractString(req, "assetId");
                    String caption = TokenService.extractString(req, "caption");
                    if (assetId == null || assetId.isBlank()) {
                        writeJson(ex, 400, "{\"ok\":false,\"code\":\"NO_ASSET\"}");
                        return;
                    }
                    Optional<AssetStore.GoneReason> gone = assets.goneReason(assetId);
                    if (gone.isPresent()) {
                        writeJson(
                                ex,
                                410,
                                "{\"ok\":false,\"code\":\"ASSET_"
                                        + gone.get().name()
                                        + "\",\"assetId\":\""
                                        + assetId
                                        + "\"}");
                        return;
                    }
                    Optional<AssetStore.AssetMeta> meta = assets.get(assetId);
                    Optional<byte[]> bytes;
                    try {
                        bytes = assets.readBytes(assetId);
                    } catch (IOException ioe) {
                        writeJson(ex, 500, "{\"ok\":false,\"code\":\"READ_FAIL\"}");
                        return;
                    }
                    if (meta.isEmpty() || bytes.isEmpty()) {
                        writeJson(ex, 404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
                        return;
                    }
                    String filename = assets.filename(assetId).orElse(assetId + ".bin");
                    try {
                        DiscordWebhookPoster.Result posted =
                                discord.post(
                                        bytes.get(),
                                        filename,
                                        meta.get().mime(),
                                        caption == null
                                                ? ("Fugu upload assetId=" + assetId)
                                                : caption);
                        if (!posted.ok()) {
                            writeJson(
                                    ex,
                                    502,
                                    "{\"ok\":false,\"code\":\""
                                            + posted.code()
                                            + "\",\"detail\":\""
                                            + escape(posted.detail())
                                            + "\"}");
                            return;
                        }
                        String att =
                                posted.attachmentUrl() == null ? "" : posted.attachmentUrl();
                        String msg = posted.messageUrl() == null ? "" : posted.messageUrl();
                        writeJson(
                                ex,
                                200,
                                "{\"ok\":true,\"assetId\":\""
                                        + assetId
                                        + "\",\"messageUrl\":\""
                                        + escape(msg)
                                        + "\",\"attachmentUrl\":\""
                                        + escape(att)
                                        + "\"}");
                    } catch (IOException ioe) {
                        writeJson(
                                ex,
                                502,
                                "{\"ok\":false,\"code\":\"DISCORD_IO\",\"detail\":\""
                                        + escape(ioe.getMessage())
                                        + "\"}");
                    }
                });
        ThreadPoolExecutor httpExecutor =
                new ThreadPoolExecutor(
                        16,
                        16,
                        0L,
                        TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(256),
                        new ThreadPoolExecutor.AbortPolicy());
        server.setExecutor(httpExecutor);
        server.start();
        System.out.println(
                "MediaGateway listening on http://127.0.0.1:"
                        + port
                        + " deployment="
                        + deploymentId
                        + " assets="
                        + assetRoot.toAbsolutePath()
                        + " assetTtlSec="
                        + assets.assetTtlSeconds()
                        + " discord="
                        + discord.enabled()
                        + " production="
                        + production);
    }

    private static byte[] readLimited(InputStream in, int limitPlusOne) throws IOException {
        byte[] buf = in.readNBytes(limitPlusOne);
        return buf;
    }

    private static String readSmallJson(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(8193);
        if (raw.length > 8192) {
            return "";
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /** Returns null when the body is over 8 KiB, so callers can return 413. */
    private static String readSmallJsonOrNull(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(8193);
        if (raw.length > 8192) {
            return null;
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /** Public read-only resource packs (currently the Discord soundboard pack). */
    private static final Semaphore PACK_GATE = new Semaphore(8);
    private static final TokenRateGate PACK_RATE = new TokenRateGate(30, 10_000L);

    private static void servePack(HttpExchange ex, Path root) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
            return;
        }
        String path = ex.getRequestURI().getPath();
        String prefix = "/packs/";
        if (!path.startsWith(prefix)) {
            writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
            return;
        }
        String name = path.substring(prefix.length());
        if (name.isBlank()
                || name.contains("/")
                || name.contains("\\")
                || name.startsWith(".")
                || !name.matches("[A-Za-z0-9._-]+\\.zip")) {
            writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
            return;
        }
        Path file = root.resolve(name).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
            return;
        }
        long size = Files.size(file);
        if (size <= 0 || size > 64L * 1024L * 1024L) {
            writeJson(ex, 413, "{\"ok\":false,\"code\":\"PACK_TOO_LARGE\"}");
            return;
        }
        if (!PACK_RATE.allow("packs", System.currentTimeMillis())) {
            writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
            return;
        }
        if (!PACK_GATE.tryAcquire()) {
            writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
            return;
        }
        try {
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, size);
            try (InputStream in = Files.newInputStream(file);
                    OutputStream out = ex.getResponseBody()) {
                in.transferTo(out);
            }
        } finally {
            PACK_GATE.release();
        }
    }

    static Optional<String> validateEmojiFixtureDir(boolean production, Path emojiFixtureDir) {
        if (production && emojiFixtureDir != null) {
            return Optional.of("--emoji-fixture-dir is not allowed with --production");
        }
        return Optional.empty();
    }

    private static void writeEmojiReply(HttpExchange ex, EmojiProxyService.EmojiReply reply)
            throws IOException {
        if (reply.contentType() != null) {
            ex.getResponseHeaders().set("Content-Type", reply.contentType());
        }
        if (reply.etag() != null) {
            ex.getResponseHeaders().set("ETag", reply.etag());
        }
        ex.getResponseHeaders().set("Cache-Control", reply.cacheControl());
        if (reply.status() == 304) {
            ex.sendResponseHeaders(304, -1);
            return;
        }
        ex.sendResponseHeaders(reply.status(), reply.body().length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(reply.body());
        }
    }

    private static void writeReply(HttpExchange ex, GatewayActions.Reply reply) throws IOException {
        ex.getResponseHeaders().add("Content-Type", reply.contentType());
        ex.getResponseHeaders().add("Cache-Control", "no-store");
        ex.sendResponseHeaders(reply.status(), reply.body().length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(reply.body());
        }
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().add("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** Constant-time comparison for the shared control secret. */
    private static boolean secretMatches(String supplied, String expected) {
        if (supplied == null || expected == null) {
            return false;
        }
        return MessageDigest.isEqual(
                supplied.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
