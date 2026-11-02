package dev.fugu.media.bridge;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

/**
 * Accept only a plain http(s) origin for the Companion's gateway hint.
 * A path, query, fragment, userinfo, or an invalid port is refused.
 */
public final class GatewayOrigin {
    public static final int MAX_CHARS = 300;

    private GatewayOrigin() {}

    public static Optional<String> accept(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > MAX_CHARS) {
            return Optional.empty();
        }
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException ex) {
            return Optional.empty();
        }
        if (uri.getUserInfo() != null) {
            return Optional.empty();
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            return Optional.empty();
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return Optional.empty();
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) {
            return Optional.empty();
        }
        String path = uri.getPath();
        if (path != null && !path.isEmpty() && !path.equals("/")) {
            return Optional.empty();
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return Optional.empty();
        }
        String normalized =
                value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        return Optional.of(normalized);
    }
}
