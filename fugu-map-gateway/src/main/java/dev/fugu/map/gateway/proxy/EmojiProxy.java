package dev.fugu.map.gateway.proxy;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Allowlisted Discord CDN emoji proxy with PNG/GIF magic verification and 512-entry LRU
 * (B-242d §3.2). Never trusts unvalidated IDs or {@code media-gateway.secret}.
 */
public final class EmojiProxy {
    public static final int MAX_EMOJI_BYTES = ProxyHttpSupport.MAX_SMALL_MEDIA_BYTES;
    public static final int CACHE_CAPACITY = 512;
    public static final String CACHE_CONTROL = "private, max-age=86400";
    private static final Pattern EMOJI_ID_PATTERN = Pattern.compile("^\\d{17,20}$");

    private record CachedEmoji(String contentType, byte[] body, String etag) {
    }

    private final GatewayWorldState worldState;
    private final ProxyHttpSupport.UpstreamFetcher fetcher;
    private final LruCache<String, CachedEmoji> cache = new LruCache<>(CACHE_CAPACITY);

    public EmojiProxy(MapGatewayConfig config, GatewayWorldState worldState) {
        this(worldState);
        Objects.requireNonNull(config, "config");
    }

    public EmojiProxy(GatewayWorldState worldState) {
        this(worldState, ProxyHttpSupport.defaultHttpFetcher());
    }

    EmojiProxy(GatewayWorldState worldState, ProxyHttpSupport.UpstreamFetcher fetcher) {
        this.worldState = Objects.requireNonNull(worldState, "worldState");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
    }

    public ProxyResponse fetch(String emojiId) {
        if (emojiId == null || !EMOJI_ID_PATTERN.matcher(emojiId).matches()) {
            return ProxyResponse.error(400, "INVALID_EMOJI_ID");
        }
        if (!worldState.isAllowedEmojiId(emojiId)) {
            return ProxyResponse.error(404, "EMOJI_NOT_ALLOWED");
        }
        Optional<CachedEmoji> cached = cache.get(emojiId);
        if (cached.isPresent()) {
            CachedEmoji e = cached.get();
            return ProxyResponse.ok(e.contentType(), e.body(), CACHE_CONTROL, e.etag());
        }

        URI pngUri = URI.create("https://cdn.discordapp.com/emojis/" + emojiId + ".png?size=64");
        ProxyResponse pngAttempt = tryFetchImage(emojiId, pngUri, false);
        if (pngAttempt != null) {
            return pngAttempt;
        }

        URI gifUri = URI.create("https://cdn.discordapp.com/emojis/" + emojiId + ".gif?size=64");
        ProxyResponse gifAttempt = tryFetchImage(emojiId, gifUri, true);
        if (gifAttempt != null) {
            return gifAttempt;
        }

        return ProxyResponse.error(502, "UPSTREAM_ERROR");
    }

    private ProxyResponse tryFetchImage(String emojiId, URI uri, boolean gifFallback) {
        ProxyHttpSupport.UpstreamResult res;
        try {
            res = fetcher.fetch(uri, Map.of(), MAX_EMOJI_BYTES);
        } catch (ProxyHttpSupport.BodyTooLargeException ex) {
            return ProxyResponse.error(502, "BODY_TOO_LARGE");
        } catch (IOException ex) {
            return null;
        }
        if (res.status() == 404 || res.status() == 415) {
            return gifFallback ? ProxyResponse.error(404, "NOT_FOUND") : null;
        }
        if (res.status() != 200) {
            return ProxyResponse.error(502, "UPSTREAM_ERROR");
        }
        byte[] body = res.body();
        if (body.length > MAX_EMOJI_BYTES) {
            return ProxyResponse.error(502, "BODY_TOO_LARGE");
        }
        if (!gifFallback) {
            if (!ProxyHttpSupport.isPngMagic(body)) {
                return ProxyResponse.error(502, "INVALID_PNG");
            }
            String etag = "\"emoji-" + emojiId + "-png\"";
            cache.put(emojiId, new CachedEmoji("image/png", body, etag));
            return ProxyResponse.ok("image/png", body, CACHE_CONTROL, etag);
        } else {
            if (!ProxyHttpSupport.isGifMagic(body)) {
                return ProxyResponse.error(502, "INVALID_GIF");
            }
            String etag = "\"emoji-" + emojiId + "-gif\"";
            cache.put(emojiId, new CachedEmoji("image/gif", body, etag));
            return ProxyResponse.ok("image/gif", body, CACHE_CONTROL, etag);
        }
    }
}
