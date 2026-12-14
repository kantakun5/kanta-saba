package dev.fugu.map.gateway.http;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Serves allowlisted static assets under classpath {@code web/} only.
 * Rejects path traversal, {@code ..}, backslashes, and unpermitted extensions/paths.
 */
public final class StaticAssetRegistry {
    public static final int MAX_PATH_LENGTH = 256;
    private static final String CLASSPATH_PREFIX = "web/";
    private static final Set<String> ALLOWED_ROOT_FILES = Set.of("index.html", "login.html");
    private static final Map<String, String> CONTENT_TYPES = Map.of(
            ".html", "text/html; charset=utf-8",
            ".css", "text/css; charset=utf-8",
            ".js", "application/javascript; charset=utf-8",
            ".txt", "text/plain; charset=utf-8",
            ".json", "application/json; charset=utf-8",
            ".png", "image/png",
            ".woff2", "font/woff2");

    public record Asset(String path, String contentType, byte[] bytes) {
        public Asset {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    private final Function<String, byte[]> loader;
    private final ConcurrentHashMap<String, Asset> cache = new ConcurrentHashMap<>();

    public StaticAssetRegistry(Function<String, byte[]> loader) {
        this.loader = loader;
    }

    public static StaticAssetRegistry defaultClasspath() {
        ClassLoader cl = StaticAssetRegistry.class.getClassLoader();
        return new StaticAssetRegistry(relativePath -> {
            try (InputStream in = cl.getResourceAsStream(CLASSPATH_PREFIX + relativePath)) {
                if (in == null) {
                    return null;
                }
                return in.readAllBytes();
            } catch (IOException ex) {
                return null;
            }
        });
    }

    public Optional<Asset> resolve(String relativePath) {
        String normalized = normalizePermittedPath(relativePath);
        if (normalized == null) {
            return Optional.empty();
        }
        String contentType = contentTypeFor(normalized);
        if (contentType == null) {
            return Optional.empty();
        }
        Asset cached = cache.get(normalized);
        if (cached != null) {
            return Optional.of(cached);
        }
        byte[] loaded = loader.apply(normalized);
        if (loaded == null) {
            return Optional.empty();
        }
        Asset asset = new Asset(normalized, contentType, loaded);
        Asset existing = cache.putIfAbsent(normalized, asset);
        return Optional.of(existing != null ? existing : asset);
    }

    int cachedAssetCount() {
        return cache.size();
    }

    public static String normalizePermittedPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.length() > MAX_PATH_LENGTH) {
            return null;
        }
        if (rawPath.indexOf('\\') >= 0 || rawPath.indexOf('\0') >= 0 || rawPath.indexOf('%') >= 0
                || rawPath.startsWith("/") || rawPath.endsWith("/")) {
            return null;
        }
        String[] segments = rawPath.split("/", -1);
        if (segments.length == 0) {
            return null;
        }
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg) || seg.startsWith(".")) {
                return null;
            }
            for (int i = 0; i < seg.length(); i++) {
                char c = seg.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9')
                        || c == '.' || c == '_' || c == '-';
                if (!ok) {
                    return null;
                }
            }
        }
        if (segments.length == 1) {
            return ALLOWED_ROOT_FILES.contains(rawPath) ? rawPath : null;
        }
        String top = segments[0];
        if (!"assets".equals(top) && !"vendor".equals(top)) {
            return null;
        }
        return rawPath;
    }

    public static String contentTypeFor(String path) {
        if (path == null) {
            return null;
        }
        int dot = path.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        String ext = path.substring(dot);
        return CONTENT_TYPES.get(ext);
    }
}
