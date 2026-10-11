package dev.fugu.media.gateway;

import java.net.IDN;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Discord CDN allowlist. Clients must not fetch these URLs; only the gateway does.
 * Keep the host rules in sync with fugu-media-bridge {@code DiscordCdnUrls}.
 */
public final class DiscordCdnUrls {
    public static final int MAX_URL_CHARS = 2000;
    public static final Set<String> HOSTS = Set.of("cdn.discordapp.com", "media.discordapp.net");

    private DiscordCdnUrls() {}

    /** Empty when the URL may be fetched. Otherwise a stable reject code. */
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
        return reject(uri);
    }

    public static Optional<String> reject(URI uri) {
        if (uri == null) {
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

    /** True when the address is a normal public unicast target. */
    public static boolean isPublicAddress(InetAddress addr) {
        if (addr == null) {
            return false;
        }
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return false;
        }
        byte[] raw = addr.getAddress();
        if (raw.length == 4) {
            int a = raw[0] & 0xff;
            int b = raw[1] & 0xff;
            if (a == 0 || a == 127) {
                return false;
            }
            // 100.64.0.0/10 CGNAT
            if (a == 100 && b >= 64 && b <= 127) {
                return false;
            }
            // 198.18.0.0/15 benchmark
            if (a == 198 && (b == 18 || b == 19)) {
                return false;
            }
            return true;
        }
        if (raw.length == 16) {
            int a = raw[0] & 0xff;
            // fc00::/7 unique local
            if ((a & 0xfe) == 0xfc) {
                return false;
            }
            return true;
        }
        return false;
    }

    /** Resolve {@code host} and reject unless every address is public. */
    public static Optional<String> rejectResolved(String host) {
        if (host == null || host.isBlank()) {
            return Optional.of("BAD_HOST");
        }
        InetAddress[] all;
        try {
            all = InetAddress.getAllByName(host);
        } catch (Exception ex) {
            return Optional.of("DNS");
        }
        if (all.length == 0) {
            return Optional.of("DNS");
        }
        for (InetAddress addr : all) {
            if (!isPublicAddress(addr)) {
                return Optional.of("SSRF");
            }
        }
        return Optional.empty();
    }

    public static String dedupeKey(URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.getPath() == null ? "" : uri.getPath();
        return host + path;
    }
}
