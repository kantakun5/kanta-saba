package dev.fugu.map.gateway.proxy;

import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Known-UUID-only skin proxy with strict {@code textures.minecraft.net} allowlist,
 * 24-hour LRU cache, and built-in Steve/Alex PNG fallback (B-242d §3.2).
 */
public final class SkinProxy {
    public static final int MAX_SKIN_BYTES = ProxyHttpSupport.MAX_SMALL_MEDIA_BYTES;
    public static final int CACHE_CAPACITY = 512;
    public static final long CACHE_TTL_MS = 86_400_000L;
    public static final String CACHE_CONTROL = "private, max-age=3600";
    private static final Pattern ALLOWED_SKIN_URL =
            Pattern.compile("^https://textures\\.minecraft\\.net/texture/[0-9a-f]{40,128}$");

    private final GatewayWorldState worldState;
    private final ProxyHttpSupport.UpstreamFetcher fetcher;
    private final LruCache<UUID, byte[]> cache;

    public SkinProxy(MapGatewayConfig config, GatewayWorldState worldState) {
        this(worldState);
        Objects.requireNonNull(config, "config");
    }

    public SkinProxy(GatewayWorldState worldState) {
        this(worldState, ProxyHttpSupport.defaultHttpFetcher(), System::currentTimeMillis);
    }

    SkinProxy(GatewayWorldState worldState, ProxyHttpSupport.UpstreamFetcher fetcher, LongSupplier clockMs) {
        this.worldState = Objects.requireNonNull(worldState, "worldState");
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.cache = new LruCache<>(CACHE_CAPACITY, CACHE_TTL_MS, Objects.requireNonNull(clockMs, "clockMs"));
    }

    public ProxyResponse fetch(UUID uuid) {
        if (uuid == null) {
            return ProxyResponse.error(400, "INVALID_UUID");
        }
        if (!worldState.isKnownProfileUuid(uuid)) {
            return ProxyResponse.error(404, "UNKNOWN_PROFILE");
        }
        Optional<byte[]> cached = cache.get(uuid);
        if (cached.isPresent()) {
            return ProxyResponse.ok("image/png", cached.get(), CACHE_CONTROL, "\"skin-" + uuid + "\"");
        }

        Optional<String> urlOpt = worldState.skinUrlFor(uuid);
        if (urlOpt.isEmpty() || urlOpt.get().isBlank()) {
            byte[] fallback = FallbackSkinPng.forUuid(uuid);
            return ProxyResponse.ok("image/png", fallback, CACHE_CONTROL, "\"fallback-" + uuid + "\"");
        }

        String url = normalizeSkinUrl(urlOpt.get());
        if (!ALLOWED_SKIN_URL.matcher(url).matches()) {
            return ProxyResponse.error(403, "DISALLOWED_SKIN_URL");
        }

        try {
            ProxyHttpSupport.UpstreamResult upstream = fetcher.fetch(URI.create(url), Map.of(), MAX_SKIN_BYTES);
            if (upstream.status() == 200) {
                byte[] body = upstream.body();
                if (body.length <= MAX_SKIN_BYTES && ProxyHttpSupport.isPngMagic(body)) {
                    cache.put(uuid, body);
                    return ProxyResponse.ok("image/png", body, CACHE_CONTROL, "\"skin-" + uuid + "\"");
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall back to built-in Steve/Alex PNG on transient fetch/decode failure.
        }

        byte[] fallback = FallbackSkinPng.forUuid(uuid);
        return ProxyResponse.ok("image/png", fallback, CACHE_CONTROL, "\"fallback-" + uuid + "\"");
    }

    static String normalizeSkinUrl(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.startsWith("http://textures.minecraft.net/texture/")) {
            return "https://" + trimmed.substring("http://".length());
        }
        return trimmed;
    }
}
