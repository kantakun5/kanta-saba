package dev.fugu.media.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
                case "--discord-webhook-url" -> webhookUrl = args[++i];
                case "--discord-webhook-file" -> webhookFile = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("unknown arg");
            }
        }
        GatewaySecret.Decision secretDecision = GatewaySecret.resolve(production, inlineSecret, secretFile);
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
        final String controlSecret = secretDecision.secret();
        String secret = controlSecret;
        TokenService tokens = new TokenService(secret, deploymentId, ttl);
        final int maxBody = maxBytes;
        InspectService inspect = new InspectService(maxBody);
        Path assetRoot = Path.of("media-assets");
        AssetStore assets = new AssetStore(assetRoot, assetTtl);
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
                                        + "}"));
        String dep = deploymentId;
        server.createContext(
                "/v1/token",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    String sub = TokenService.extractString(body.isBlank() ? "{\"sub\":\"anonymous\"}" : body, "sub");
                    if (sub == null || sub.isBlank()) {
                        sub = "anonymous";
                    }
                    String token = tokens.issue(sub, "media-upload");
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
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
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
                    if (!assets.consumeJti(claims.jti())) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"TOKEN_REPLAY\"}");
                        return;
                    }
                    String ctype = ex.getRequestHeaders().getFirst("Content-Type");
                    byte[] raw = readLimited(ex.getRequestBody(), maxBody + 1);
                    InspectService.Result result = inspect.inspect(raw, ctype);
                    if (!result.ok()) {
                        writeJson(
                                ex,
                                400,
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
                        GatewayActions.Reply reply =
                                GatewayActions.previewBytes(tokens, assets, dep, id, auth, accept);
                        writeReply(ex, reply);
                        return;
                    }
                    if ("POST".equalsIgnoreCase(method) && readTokenPath) {
                        String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                        if (hdr == null || !hdr.equals(controlSecret)) {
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
                        writeJson(
                                ex,
                                200,
                                "{\"ok\":true,\"assetId\":\""
                                        + m.assetId()
                                        + "\",\"mime\":\""
                                        + m.mime()
                                        + "\",\"bytes\":"
                                        + m.bytes()
                                        + ",\"sub\":\""
                                        + escape(m.subject())
                                        + "\",\"expires\":"
                                        + m.expiresEpochSec()
                                        + "}");
                        return;
                    }
                    if ("DELETE".equalsIgnoreCase(method) && !metaPath && parts.length == 4) {
                        String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                        if (hdr == null || !hdr.equals(controlSecret)) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                            return;
                        }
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
                    if (hdr == null || !hdr.equals(controlSecret)) {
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
                "/v1/discord/post",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                    if (hdr == null || !hdr.equals(controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    if (!discord.enabled()) {
                        writeJson(ex, 503, "{\"ok\":false,\"code\":\"DISCORD_DISABLED\"}");
                        return;
                    }
                    String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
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
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println(
                "MediaGateway listening on http://127.0.0.1:"
                        + port
                        + " deployment="
                        + deploymentId
                        + " secretFp="
                        + tokens.secretFingerprint()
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
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
