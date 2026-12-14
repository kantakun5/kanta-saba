package dev.fugu.map.gateway.proxy;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import java.io.IOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Loopback proxy for B-233 custom block 6-face texture strips (B-242d §3.2).
 *
 * <p>Validates {@code ^[0-9a-f]{64}$}, fetches only from loopback
 * {@code mediaGatewayBaseUrl + "/v1/blocks/textures/world/" + sha256} (3s timeout,
 * no redirects, 64 KiB cap), verifies PNG magic and SHA-256 digest of the body,
 * and caches by {@code sha256} in a bounded 256-entry LRU.
 */
public final class BlockTextureProxy {
    public static final int MAX_TEXTURE_BYTES = ProxyHttpSupport.MAX_SMALL_MEDIA_BYTES;
    public static final int CACHE_CAPACITY = 256;
    public static final int MAX_BEARER_TOKEN_LENGTH = 4096;
    public static final String CACHE_CONTROL = "private, max-age=300, must-revalidate";
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    private final String mediaGatewayBaseUrl;
    private final ProxyHttpSupport.UpstreamFetcher fetcher;
    private final LruCache<String, byte[]> cache = new LruCache<>(CACHE_CAPACITY);

    public BlockTextureProxy(MapGatewayConfig config) {
        this(Objects.requireNonNull(config, "config").mediaGatewayBaseUrl());
    }

    public BlockTextureProxy(String mediaGatewayBaseUrl) {
        this(mediaGatewayBaseUrl, ProxyHttpSupport.defaultHttpFetcher());
    }

    BlockTextureProxy(String mediaGatewayBaseUrl, ProxyHttpSupport.UpstreamFetcher fetcher) {
        this.mediaGatewayBaseUrl = ProxyHttpSupport.validateLoopbackBaseUrl(mediaGatewayBaseUrl);
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    }

    public ProxyResponse fetch(String sha256, String optionalBearerToken) {
        if (sha256 == null || !SHA256_HEX.matcher(sha256).matches()) {
            return ProxyResponse.error(400, "INVALID_SHA256");
        }
        String tokenKey = validateBearerToken(optionalBearerToken);
        if (tokenKey == null) {
            return ProxyResponse.error(400, "INVALID_BEARER_TOKEN");
        }
        Optional<byte[]> cached = cache.get(sha256);
        if (cached.isPresent()) {
            return ProxyResponse.ok("image/png", cached.get(), CACHE_CONTROL, "\"" + sha256 + "\"");
        }

        URI uri = URI.create(mediaGatewayBaseUrl + "/v1/blocks/textures/world/" + sha256);
        Map<String, String> headers = tokenKey.isEmpty()
                ? Map.of()
                : Map.of("Authorization", "Bearer " + tokenKey);
        ProxyHttpSupport.UpstreamResult upstream;
        try {
            upstream = fetcher.fetch(uri, headers, MAX_TEXTURE_BYTES);
        } catch (ProxyHttpSupport.BodyTooLargeException ex) {
            return ProxyResponse.error(502, "BODY_TOO_LARGE");
        } catch (IOException ex) {
            return ProxyResponse.error(502, "UPSTREAM_ERROR");
        }

        if (upstream.status() == 404) {
            return ProxyResponse.error(404, "NOT_FOUND");
        }
        if (upstream.status() == 401 || upstream.status() == 403) {
            return ProxyResponse.error(upstream.status(), "UPSTREAM_FORBIDDEN");
        }
        if (upstream.status() != 200) {
            return ProxyResponse.error(502, "UPSTREAM_ERROR");
        }
        byte[] body = upstream.body();
        if (body.length > MAX_TEXTURE_BYTES) {
            return ProxyResponse.error(502, "BODY_TOO_LARGE");
        }
        if (!ProxyHttpSupport.isPngMagic(body)) {
            return ProxyResponse.error(502, "INVALID_PNG");
        }
        if (!sha256Hex(body).equals(sha256)) {
            return ProxyResponse.error(502, "SHA256_MISMATCH");
        }
        cache.put(sha256, body);
        return ProxyResponse.ok("image/png", body, CACHE_CONTROL, "\"" + sha256 + "\"");
    }

    /**
     * Validates an optional bearer token as printable ASCII without CR/LF/control chars or internal spaces.
     * Returns {@code null} when invalid, or the trimmed token (empty string if absent).
     */
    private static String validateBearerToken(String raw) {
        if (raw == null) {
            return "";
        }
        if (raw.length() > MAX_BEARER_TOKEN_LENGTH) {
            return null;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return null;
            }
        }
        String trimmed = raw.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) == ' ') {
                return null;
            }
        }
        return trimmed;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
