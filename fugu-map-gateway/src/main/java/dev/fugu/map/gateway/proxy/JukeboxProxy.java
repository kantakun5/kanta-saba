package dev.fugu.map.gateway.proxy;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import dev.fugu.map.gateway.paper.PaperStreamClient;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * Authenticated Jukebox audio/cover proxy (B-242d §3.2).
 *
 * <p>Never holds {@code media-gateway.secret}. Mints a short-lived token per request via
 * Paper 8790 RPC {@code jukebox.mintToken}, enforces 1 concurrent AUDIO stream per user (429),
 * keeps COVER requests independent of AUDIO stream slots with PNG/JPEG magic checks,
 * fails closed when Paper is disconnected (503), clamps browser AUDIO {@code Range} requests
 * to {@code [512 KiB, 1 MiB]}, never fabricates {@code Content-Range}, and never exposes
 * upstream bearer tokens to browsers.
 */
public final class JukeboxProxy {
    public static final int MIN_CHUNK_BYTES = 512 * 1024;
    public static final int MAX_CHUNK_BYTES = 1024 * 1024;
    public static final int MAX_COVER_BYTES = 512 * 1024;
    public static final String CACHE_CONTROL = "private, no-store";
    private static final Pattern HASH_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern SAFE_SESSION_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    @FunctionalInterface
    interface TokenMinter {
        Map<String, String> mintToken(UUID viewerUuid, String sessionId, String kind) throws Exception;
    }

    private final String mediaGatewayBaseUrl;
    private final int maxChunkBytes;
    private final BooleanSupplier paperEstablished;
    private final TokenMinter tokenMinter;
    private final ProxyHttpSupport.UpstreamFetcher fetcher;
    private final Set<UUID> activeAudioStreams = ConcurrentHashMap.newKeySet();

    public JukeboxProxy(MapGatewayConfig config, GatewayWorldState worldState, PaperStreamClient paperClient) {
        this(config, paperClient);
        Objects.requireNonNull(worldState, "worldState");
    }

    public JukeboxProxy(MapGatewayConfig config, PaperStreamClient paperClient) {
        this(
                Objects.requireNonNull(config, "config").mediaGatewayBaseUrl(),
                config.jukeboxMaxChunkBytes(),
                paperClient);
    }

    public JukeboxProxy(String mediaGatewayBaseUrl, long jukeboxMaxChunkBytes, PaperStreamClient paperClient) {
        this(
                mediaGatewayBaseUrl,
                jukeboxMaxChunkBytes,
                Objects.requireNonNull(paperClient, "paperClient")::isEstablished,
                (viewerUuid, sessionId, kind) -> paperClient.callRpc(
                                "jukebox.mintToken",
                                Map.of(
                                        "viewerUuid", viewerUuid.toString(),
                                        "sessionId", sessionId,
                                        "kind", kind))
                        .get(PaperStreamClient.DEFAULT_RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS),
                ProxyHttpSupport.defaultHttpFetcher());
    }

    JukeboxProxy(
            String mediaGatewayBaseUrl,
            long jukeboxMaxChunkBytes,
            BooleanSupplier paperEstablished,
            TokenMinter tokenMinter,
            ProxyHttpSupport.UpstreamFetcher fetcher) {
        this.mediaGatewayBaseUrl = ProxyHttpSupport.validateLoopbackBaseUrl(mediaGatewayBaseUrl);
        this.maxChunkBytes = clampMaxChunkBytes(jukeboxMaxChunkBytes);
        this.paperEstablished = Objects.requireNonNull(paperEstablished, "paperEstablished");
        this.tokenMinter = Objects.requireNonNull(tokenMinter, "tokenMinter");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    }

    public int maxChunkBytes() {
        return maxChunkBytes;
    }

    public ProxyResponse fetch(UUID viewerMcUuid, String sessionId, String kind, String rangeHeader) {
        if (viewerMcUuid == null) {
            return ProxyResponse.error(401, "UNAUTHORIZED", CACHE_CONTROL);
        }
        if (sessionId == null || !SAFE_SESSION_ID.matcher(sessionId).matches()) {
            return ProxyResponse.error(400, "INVALID_SESSION_ID", CACHE_CONTROL);
        }
        String normalizedKind = normalizeKind(kind);
        if (normalizedKind == null) {
            return ProxyResponse.error(400, "INVALID_KIND", CACHE_CONTROL);
        }

        if ("COVER".equals(normalizedKind)) {
            if (!paperEstablished.getAsBoolean()) {
                return ProxyResponse.error(503, "PAPER_UNAVAILABLE", CACHE_CONTROL);
            }
            return fetchCover(viewerMcUuid, sessionId);
        }

        ClampedRange range = parseAndClampRange(rangeHeader, maxChunkBytes);
        if (range == null) {
            return ProxyResponse.error(400, "BAD_RANGE", CACHE_CONTROL);
        }
        if (!paperEstablished.getAsBoolean()) {
            return ProxyResponse.error(503, "PAPER_UNAVAILABLE", CACHE_CONTROL);
        }
        if (!activeAudioStreams.add(viewerMcUuid)) {
            return ProxyResponse.error(429, "TOO_MANY_STREAMS", CACHE_CONTROL);
        }
        try {
            return fetchAudioHoldingSlot(viewerMcUuid, sessionId, range);
        } finally {
            activeAudioStreams.remove(viewerMcUuid);
        }
    }

    private ProxyResponse fetchCover(UUID viewerMcUuid, String sessionId) {
        MintedToken minted = mintOrError(viewerMcUuid, sessionId, "COVER");
        if (minted.error() != null) {
            return minted.error();
        }
        URI uri = URI.create(mediaGatewayBaseUrl + "/v1/jukebox/cover/" + minted.targetHash());
        Map<String, String> headers = Map.of("Authorization", "Bearer " + minted.token());

        ProxyHttpSupport.UpstreamResult upstream;
        try {
            upstream = fetcher.fetch(uri, headers, MAX_COVER_BYTES);
        } catch (ProxyHttpSupport.BodyTooLargeException ex) {
            return ProxyResponse.error(502, "COVER_TOO_LARGE", CACHE_CONTROL);
        } catch (IOException ex) {
            return ProxyResponse.error(502, "UPSTREAM_ERROR", CACHE_CONTROL);
        }

        int status = upstream.status();
        if (status != 200) {
            return mapNonSuccessStatus(status);
        }
        byte[] body = upstream.body();
        if (body.length > MAX_COVER_BYTES) {
            return ProxyResponse.error(502, "COVER_TOO_LARGE", CACHE_CONTROL);
        }
        String contentType;
        if (ProxyHttpSupport.isPngMagic(body)) {
            contentType = "image/png";
        } else if (ProxyHttpSupport.isJpegMagic(body)) {
            contentType = "image/jpeg";
        } else {
            return ProxyResponse.error(502, "INVALID_COVER_IMAGE", CACHE_CONTROL);
        }
        String etag = "\"" + minted.targetHash() + "\"";
        return ProxyResponse.ok(contentType, body, CACHE_CONTROL, etag);
    }

    private ProxyResponse fetchAudioHoldingSlot(UUID viewerMcUuid, String sessionId, ClampedRange range) {
        MintedToken minted = mintOrError(viewerMcUuid, sessionId, "AUDIO");
        if (minted.error() != null) {
            return minted.error();
        }
        URI uri = URI.create(mediaGatewayBaseUrl + "/v1/jukebox/audio/" + minted.targetHash());
        Map<String, String> headers = Map.of(
                "Authorization", "Bearer " + minted.token(),
                "Range", "bytes=" + range.start() + "-" + range.end());

        ProxyHttpSupport.UpstreamResult upstream;
        try {
            upstream = fetcher.fetch(uri, headers, maxChunkBytes);
        } catch (ProxyHttpSupport.BodyTooLargeException ex) {
            return ProxyResponse.error(502, "CHUNK_TOO_LARGE", CACHE_CONTROL);
        } catch (IOException ex) {
            return ProxyResponse.error(502, "UPSTREAM_ERROR", CACHE_CONTROL);
        }

        int status = upstream.status();
        if (status == 206) {
            byte[] body = upstream.body();
            if (body.length > maxChunkBytes) {
                return ProxyResponse.error(502, "CHUNK_TOO_LARGE", CACHE_CONTROL);
            }
            String contentRange = upstream.contentRange();
            if (contentRange == null || contentRange.isBlank()) {
                return ProxyResponse.error(502, "BAD_UPSTREAM_RANGE", CACHE_CONTROL);
            }
            String contentType = sanitizeAudioContentType(upstream.contentType());
            String etag = "\"" + minted.targetHash() + "\"";
            return ProxyResponse.partial(contentType, body, CACHE_CONTROL, etag, contentRange);
        }
        if (status == 200) {
            if (range.start() > 0L) {
                return ProxyResponse.error(502, "BAD_UPSTREAM_RANGE", CACHE_CONTROL);
            }
            byte[] body = upstream.body();
            if (body.length > maxChunkBytes) {
                return ProxyResponse.error(502, "CHUNK_TOO_LARGE", CACHE_CONTROL);
            }
            String contentType = sanitizeAudioContentType(upstream.contentType());
            String etag = "\"" + minted.targetHash() + "\"";
            return new ProxyResponse(200, contentType, body, CACHE_CONTROL, etag, null, true, null);
        }
        if (status == 416) {
            String cr = upstream.contentRange() != null ? upstream.contentRange() : "bytes */0";
            return new ProxyResponse(416, "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"RANGE_NOT_SATISFIABLE\"}".getBytes(StandardCharsets.UTF_8),
                    CACHE_CONTROL, null, cr, true, "RANGE_NOT_SATISFIABLE");
        }
        return mapNonSuccessStatus(status);
    }

    private record MintedToken(String targetHash, String token, ProxyResponse error) {
    }

    private MintedToken mintOrError(UUID viewerMcUuid, String sessionId, String kind) {
        Map<String, String> rpc;
        try {
            rpc = tokenMinter.mintToken(viewerMcUuid, sessionId, kind);
        } catch (Exception ex) {
            return new MintedToken(null, null, ProxyResponse.error(503, "PAPER_RPC_FAILED", CACHE_CONTROL));
        }
        if (rpc == null || !"true".equalsIgnoreCase(rpc.get("ok"))) {
            String err = rpc == null ? "paper_rpc_error" : rpc.getOrDefault("error", "paper_rpc_error");
            int status = "main_thread_unavailable".equals(err) || "jukebox_unavailable".equals(err) ? 503 : 403;
            return new MintedToken(null, null, ProxyResponse.error(status, "MINT_DENIED", CACHE_CONTROL));
        }
        if (!"true".equalsIgnoreCase(rpc.get("allowed"))) {
            String reason = rpc.getOrDefault("denialReason", "visibility_denied");
            int status = "session_not_found".equals(reason) || "not_found".equals(reason) ? 404 : 403;
            return new MintedToken(null, null, ProxyResponse.error(status, reason, CACHE_CONTROL));
        }
        String targetHash = rpc.getOrDefault("targetHash", "");
        String token = rpc.getOrDefault("token", "");
        if (!HASH_PATTERN.matcher(targetHash).matches() || token.isBlank()) {
            return new MintedToken(null, null, ProxyResponse.error(502, "INVALID_TOKEN_RESPONSE", CACHE_CONTROL));
        }
        return new MintedToken(targetHash, token, null);
    }

    private static ProxyResponse mapNonSuccessStatus(int status) {
        if (status == 404) {
            return ProxyResponse.error(404, "NOT_FOUND", CACHE_CONTROL);
        }
        if (status == 401 || status == 403) {
            return ProxyResponse.error(403, "UPSTREAM_FORBIDDEN", CACHE_CONTROL);
        }
        if (status == 429) {
            return ProxyResponse.error(429, "UPSTREAM_BUSY", CACHE_CONTROL);
        }
        return ProxyResponse.error(502, "UPSTREAM_ERROR", CACHE_CONTROL);
    }

    private record ClampedRange(long start, long end) {
    }

    static ClampedRange parseAndClampRange(String rangeHeader, int maxChunkBytes) {
        if (rangeHeader == null || rangeHeader.isBlank()) {
            return new ClampedRange(0L, maxChunkBytes - 1L);
        }
        String trimmed = rangeHeader.trim();
        if (trimmed.length() < 7 || !trimmed.regionMatches(true, 0, "bytes=", 0, 6)) {
            return null;
        }
        String spec = trimmed.substring(6).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash <= 0 || spec.indexOf('-', dash + 1) >= 0) {
            return null;
        }
        String startStr = spec.substring(0, dash).trim();
        String endStr = spec.substring(dash + 1).trim();
        long start;
        try {
            start = Long.parseLong(startStr);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (start < 0L) {
            return null;
        }
        long maxEnd = start > Long.MAX_VALUE - (maxChunkBytes - 1L)
                ? Long.MAX_VALUE
                : start + (maxChunkBytes - 1L);
        if (endStr.isEmpty()) {
            return new ClampedRange(start, maxEnd);
        }
        long end;
        try {
            end = Long.parseLong(endStr);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (end < start) {
            return null;
        }
        return new ClampedRange(start, Math.min(end, maxEnd));
    }

    private static int clampMaxChunkBytes(long configured) {
        if (configured < MIN_CHUNK_BYTES) {
            return MIN_CHUNK_BYTES;
        }
        if (configured > MAX_CHUNK_BYTES) {
            return MAX_CHUNK_BYTES;
        }
        return (int) configured;
    }

    private static String normalizeKind(String kind) {
        if (kind == null) {
            return null;
        }
        String upper = kind.trim().toUpperCase(Locale.ROOT);
        return ("AUDIO".equals(upper) || "COVER".equals(upper)) ? upper : null;
    }

    private static String sanitizeAudioContentType(String upstreamType) {
        if (upstreamType != null) {
            String base = upstreamType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            if (base.equals("audio/ogg") || base.equals("audio/flac") || base.equals("audio/mpeg")
                    || base.equals("application/octet-stream")) {
                return base;
            }
        }
        return "audio/ogg";
    }
}
