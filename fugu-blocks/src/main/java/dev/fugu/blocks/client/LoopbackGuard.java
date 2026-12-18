package dev.fugu.blocks.client;

import java.net.URI;
import java.util.Objects;

/**
 * Loopback-only endpoint guard (B-233b design 5.1): Worker and Gateway base
 * URIs must be literal {@code 127.0.0.1} or {@code [::1]} over http/https.
 * Hostnames such as {@code localhost} are rejected even though the servers
 * accept them, because name resolution is not a loopback proof. URI user-info
 * is rejected as well.
 */
public final class LoopbackGuard {
    private LoopbackGuard() {}

    public static boolean isLoopbackHost(String host) {
        // URI.getHost() may retain the brackets for IPv6 literals.
        return "127.0.0.1".equals(host) || "::1".equals(host) || "[::1]".equals(host);
    }

    /** Returns the URI unchanged when loopback-compliant, else throws. */
    public static URI requireLoopback(URI uri) {
        Objects.requireNonNull(uri, "uri");
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("loopback URI must use http/https: " + uri.getScheme());
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("loopback URI must not carry user-info");
        }
        if (!isLoopbackHost(uri.getHost())) {
            throw new IllegalArgumentException(
                    "loopback URI host must be 127.0.0.1 or [::1]: " + uri.getHost());
        }
        return uri;
    }

    /** Resolves {@code path} under a validated loopback base and re-validates. */
    public static URI resolve(URI baseUri, String path) {
        requireLoopback(baseUri);
        Objects.requireNonNull(path, "path");
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("path must start with '/': " + path);
        }
        String base = baseUri.toString();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return requireLoopback(URI.create(base + path));
    }
}
