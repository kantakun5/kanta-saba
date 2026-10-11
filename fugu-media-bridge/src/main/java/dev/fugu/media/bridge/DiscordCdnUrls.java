package dev.fugu.media.bridge;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Same host rules as the gateway {@code DiscordCdnUrls}. Paper never downloads the URL.
 */
public final class DiscordCdnUrls {
    public static final int MAX_URL_CHARS = 2000;
    public static final Set<String> HOSTS = Set.of("cdn.discordapp.com", "media.discordapp.net");

    private DiscordCdnUrls() {}

    public static Optional<String> reject(String raw) {
        if (raw == null
                || raw.isBlank()
                || raw.length() > MAX_URL_CHARS
                || raw.indexOf('"') >= 0
                || raw.indexOf('\\') >= 0
                || raw.indexOf('\n') >= 0
                || raw.indexOf('\r') >= 0) {
            return Optional.of("BAD_URL");
        }
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException ex) {
            return Optional.of("BAD_URL");
        }
        if (uri.getUserInfo() != null) {
            return Optional.of("USERINFO");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return Optional.of("BAD_SCHEME");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            return Optional.of("BAD_PORT");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return Optional.of("BAD_HOST");
        }
        String ascii;
        try {
            ascii = IDN.toASCII(host).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return Optional.of("BAD_HOST");
        }
        if (ascii.endsWith(".")) {
            ascii = ascii.substring(0, ascii.length() - 1);
        }
        if (!HOSTS.contains(ascii)) {
            return Optional.of("BAD_HOST");
        }
        String path = uri.getPath();
        if (path == null || path.isBlank() || path.contains("..") || path.indexOf('\\') >= 0) {
            return Optional.of("BAD_PATH");
        }
        return Optional.empty();
    }

    public static Optional<URI> parse(String raw) {
        if (reject(raw).isPresent()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new URI(raw.trim()));
        } catch (URISyntaxException ex) {
            return Optional.empty();
        }
    }

    public static String dedupeKey(URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();
        return host + path;
    }
}
