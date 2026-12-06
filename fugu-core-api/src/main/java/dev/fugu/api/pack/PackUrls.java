package dev.fugu.api.pack;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.Optional;

/**
 * URL / address rules shared by every resource-pack provider.
 *
 * <p>Rules (B-134):
 *
 * <ul>
 *   <li>An outside player (not loopback and not an RFC1918 private address) only ever receives a
 *       non-blank {@code publicUrl} that is <b>not</b> a LAN or loopback URL. LAN hosts such as
 *       {@code 192.168.*}, {@code 10.*}, {@code 172.16-31.*}, {@code 127.*} and {@code localhost}
 *       are never sent outside, because the client cannot reach them and it would leak the home
 *       network layout.
 *   <li>A local / LAN player receives {@code publicUrl} when it is set, otherwise {@code lanUrl}.
 * </ul>
 */
public final class PackUrls {
    private PackUrls() {}

    /**
     * True when the URL points at loopback, a private/reserved/link-local/CGNAT host, or a LAN
     * name, or fails strict HTTP(S) URL syntax validation (fail-closed).
     */
    public static boolean isLanOrLoopbackUrl(String url) {
        if (url == null) {
            return true;
        }
        String value = url.trim();
        if (value.isEmpty() || hasControlOrSpace(value)) {
            // Fail closed: an empty or malformed URL must never be treated as a public endpoint.
            return true;
        }
        final URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException ex) {
            return true;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return true;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!lowerScheme.equals("http") && !lowerScheme.equals("https")) {
            return true;
        }
        if (uri.getRawUserInfo() != null) {
            return true;
        }
        String authority = uri.getRawAuthority();
        if (authority == null
                || authority.isEmpty()
                || authority.indexOf('@') >= 0
                || authority.indexOf('\\') >= 0) {
            return true;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return true;
        }
        return isLanOrLoopbackHost(host);
    }

    /** True when the host name / address literal belongs to loopback or a private network. */
    public static boolean isLanOrLoopbackHost(String host) {
        if (host == null) {
            return true;
        }
        String h = host.trim();
        if (h.isEmpty() || hasDisallowedHostChars(h)) {
            return true;
        }
        if (h.charAt(0) == '[' || h.charAt(h.length() - 1) == ']') {
            if (h.length() < 2 || h.charAt(0) != '[' || h.charAt(h.length() - 1) != ']') {
                return true;
            }
            byte[] ipv6 = parseIpv6Bytes(h.substring(1, h.length() - 1));
            return ipv6 == null || isPrivateIpv6Bytes(ipv6);
        }
        while (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        if (h.isEmpty()) {
            return true;
        }
        h = h.toLowerCase(Locale.ROOT);
        if (isBlockedLocalHostname(h)) {
            return true;
        }
        if (h.indexOf(':') >= 0) {
            byte[] ipv6 = parseIpv6Bytes(h);
            return ipv6 == null || isPrivateIpv6Bytes(ipv6);
        }
        byte[] ipv4 = parseIpv4Bytes(h);
        if (ipv4 != null) {
            return isPrivateIpv4Bytes(ipv4);
        }
        return looksLikeInvalidNumericIp(h);
    }

    /** True when the connection address is loopback, site-local (RFC1918), link-local or unique-local. */
    public static boolean isLocalPlayerAddress(InetAddress address) {
        if (address == null) {
            return false;
        }
        if (address.isLoopbackAddress()
                || address.isSiteLocalAddress()
                || address.isLinkLocalAddress()
                || address.isAnyLocalAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        // IPv6 unique-local fc00::/7 is not reported by isSiteLocalAddress() any more.
        return raw.length == 16 && (raw[0] & 0xfe) == 0xfc;
    }

    /**
     * The URL to send to a player.
     *
     * @param localPlayer true for loopback / LAN connections
     * @return empty when no URL may be used (for example an outside player without a public URL)
     */
    public static Optional<String> resolveDeliveryUrl(PackEntry entry, boolean localPlayer) {
        if (entry == null) {
            return Optional.empty();
        }
        return resolveDeliveryUrl(entry.publicUrl(), entry.lanUrl(), localPlayer);
    }

    /** Same rule as {@link #resolveDeliveryUrl(PackEntry, boolean)} for raw URL pairs. */
    public static Optional<String> resolveDeliveryUrl(
            String publicUrl, String lanUrl, boolean localPlayer) {
        String pub = publicUrl == null ? "" : publicUrl.trim();
        String lan = lanUrl == null ? "" : lanUrl.trim();
        if (localPlayer) {
            if (!pub.isEmpty()) {
                return Optional.of(pub);
            }
            return lan.isEmpty() ? Optional.empty() : Optional.of(lan);
        }
        if (pub.isEmpty() || isLanOrLoopbackUrl(pub)) {
            return Optional.empty();
        }
        return Optional.of(pub);
    }

    /** Extracts the host part of {@code url} without resolving DNS. */
    public static String hostOf(String url) {
        if (url == null) {
            return null;
        }
        String value = url.trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (host != null && !host.isBlank()) {
                return stripBrackets(host).toLowerCase(Locale.ROOT);
            }
        } catch (IllegalArgumentException ignored) {
            // fall through to the manual parse below
        }
        String rest = value;
        int scheme = rest.indexOf("://");
        if (scheme >= 0) {
            rest = rest.substring(scheme + 3);
        }
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
        }
        int query = rest.indexOf('?');
        if (query >= 0) {
            rest = rest.substring(0, query);
        }
        int hash = rest.indexOf('#');
        if (hash >= 0) {
            rest = rest.substring(0, hash);
        }
        int at = rest.lastIndexOf('@');
        if (at >= 0) {
            rest = rest.substring(at + 1);
        }
        if (rest.isEmpty()) {
            return null;
        }
        if (rest.charAt(0) == '[') {
            int close = rest.indexOf(']');
            return close > 0 ? rest.substring(1, close).toLowerCase(Locale.ROOT) : null;
        }
        int firstColon = rest.indexOf(':');
        if (firstColon >= 0 && firstColon == rest.lastIndexOf(':')) {
            rest = rest.substring(0, firstColon);
        }
        if (rest.isEmpty()) {
            return null;
        }
        return rest.toLowerCase(Locale.ROOT);
    }

    public static boolean isPrivateIpv4(String host) {
        if (host == null) {
            return false;
        }
        byte[] octets = parseIpv4Bytes(host.trim());
        return octets != null && isPrivateIpv4Bytes(octets);
    }

    public static boolean isPrivateIpv6(String host) {
        if (host == null) {
            return false;
        }
        byte[] addr = parseIpv6Bytes(stripBrackets(host.trim()));
        return addr != null && isPrivateIpv6Bytes(addr);
    }

    private static boolean isBlockedLocalHostname(String h) {
        return h.equals("localhost")
                || h.endsWith(".localhost")
                || h.equals("localhost.localdomain")
                || h.endsWith(".localdomain")
                || h.equals("local")
                || h.endsWith(".local")
                || h.equals("internal")
                || h.endsWith(".internal");
    }

    private static boolean hasControlOrSpace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= ' ' || c == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDisallowedHostChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= ' ' || c == 0x7f || c == '@' || c == '/' || c == '\\' || c == '?' || c == '#') {
                return true;
            }
        }
        return false;
    }

    private static boolean looksLikeInvalidNumericIp(String h) {
        String[] labels = h.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty()) {
                return true;
            }
        }
        String last = labels[labels.length - 1];
        return isAllDigits(last) || isHexPrefixed(last);
    }

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isHexPrefixed(String s) {
        if (s.length() <= 2 || s.charAt(0) != '0' || s.charAt(1) != 'x') {
            return false;
        }
        for (int i = 2; i < s.length(); i++) {
            if (hexDigit(s.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPrivateIpv4Bytes(byte[] b) {
        return isPrivateIpv4Octets(b[0] & 0xFF, b[1] & 0xFF, b[2] & 0xFF, b[3] & 0xFF);
    }

    private static boolean isPrivateIpv4Octets(int a, int b, int c, int d) {
        if (a == 0 || a == 10 || a == 127) {
            return true;
        }
        // 100.64.0.0/10 (CGNAT)
        if (a == 100 && (b & 0xC0) == 64) {
            return true;
        }
        // 169.254.0.0/16 (link-local)
        if (a == 169 && b == 254) {
            return true;
        }
        // 172.16.0.0/12 (RFC1918)
        if (a == 172 && (b & 0xF0) == 16) {
            return true;
        }
        // 192.0.0.0/24
        if (a == 192 && b == 0 && c == 0) {
            return true;
        }
        // 192.168.0.0/16 (RFC1918)
        if (a == 192 && b == 168) {
            return true;
        }
        // 198.18.0.0/15 (benchmarking)
        if (a == 198 && (b & 0xFE) == 18) {
            return true;
        }
        // 224.0.0.0/4 (multicast) and 240.0.0.0/4 (reserved)
        return (a & 0xE0) == 224;
    }

    private static boolean isPrivateIpv6Bytes(byte[] b) {
        if (b == null || b.length != 16) {
            return true;
        }
        // :: (unspecified), ::1 (loopback), and ::/96 (IPv4-compatible IPv6): inspect low 4 bytes as IPv4.
        boolean first12Zero = true;
        for (int i = 0; i < 12; i++) {
            if (b[i] != 0) {
                first12Zero = false;
                break;
            }
        }
        if (first12Zero) {
            boolean last4Zero = b[12] == 0 && b[13] == 0 && b[14] == 0 && b[15] == 0;
            boolean isLoopback = b[12] == 0 && b[13] == 0 && b[14] == 0 && b[15] == 1;
            if (last4Zero || isLoopback) {
                return true;
            }
            return isPrivateIpv4Octets(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        // ::ffff:0:0/96 (IPv4-mapped IPv6): inspect the low 4 bytes as IPv4.
        boolean prefix10Zero = true;
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                prefix10Zero = false;
                break;
            }
        }
        if (prefix10Zero && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
            return isPrivateIpv4Octets(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        // fe80::/10 (fe80..febf link-local)
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return true;
        }
        // fec0::/10 (deprecated site-local)
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return true;
        }
        // fc00::/7 (unique-local fc00..fdff)
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
        // ff00::/8 (multicast)
        return b0 == 0xFF;
    }

    private static byte[] parseIpv4Bytes(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] octets = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            if (part.length() > 1 && part.charAt(0) == '0') {
                return null;
            }
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            octets[i] = (byte) value;
        }
        return octets;
    }

    /**
     * Pure-Java IPv6 parser (zero DNS lookups) supporting expanded, compressed ({@code ::}), and
     * IPv4-embedded tail ({@code ::ffff:127.0.0.1}) forms.
     */
    private static byte[] parseIpv6Bytes(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ':' && c != '.' && hexDigit(c) < 0) {
                return null;
            }
        }
        int doubleColon = text.indexOf("::");
        final int[] words = new int[8];
        if (doubleColon < 0) {
            if (text.startsWith(":") || text.endsWith(":")) {
                return null;
            }
            int[] parsed = parseIpv6Side(text, true);
            if (parsed == null || parsed.length != 8) {
                return null;
            }
            System.arraycopy(parsed, 0, words, 0, 8);
        } else {
            if (text.indexOf("::", doubleColon + 2) >= 0) {
                return null;
            }
            String left = text.substring(0, doubleColon);
            String right = text.substring(doubleColon + 2);
            if (left.startsWith(":")
                    || left.endsWith(":")
                    || right.startsWith(":")
                    || right.endsWith(":")) {
                return null;
            }
            int[] leftWords = parseIpv6Side(left, false);
            int[] rightWords = parseIpv6Side(right, true);
            if (leftWords == null || rightWords == null) {
                return null;
            }
            if (leftWords.length + rightWords.length >= 8) {
                return null;
            }
            System.arraycopy(leftWords, 0, words, 0, leftWords.length);
            System.arraycopy(
                    rightWords, 0, words, 8 - rightWords.length, rightWords.length);
        }
        byte[] out = new byte[16];
        for (int i = 0; i < 8; i++) {
            out[i * 2] = (byte) ((words[i] >>> 8) & 0xFF);
            out[i * 2 + 1] = (byte) (words[i] & 0xFF);
        }
        return out;
    }

    private static int[] parseIpv6Side(String side, boolean allowIpv4Tail) {
        if (side.isEmpty()) {
            return new int[0];
        }
        String[] parts = side.split(":", -1);
        int[] tmp = new int[8];
        int count = 0;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                return null;
            }
            if (part.indexOf('.') >= 0) {
                if (!allowIpv4Tail || i != parts.length - 1 || count + 2 > 8) {
                    return null;
                }
                byte[] ipv4 = parseIpv4Bytes(part);
                if (ipv4 == null) {
                    return null;
                }
                tmp[count++] = ((ipv4[0] & 0xFF) << 8) | (ipv4[1] & 0xFF);
                tmp[count++] = ((ipv4[2] & 0xFF) << 8) | (ipv4[3] & 0xFF);
            } else {
                if (part.length() > 4 || count + 1 > 8) {
                    return null;
                }
                int val = 0;
                for (int j = 0; j < part.length(); j++) {
                    int d = hexDigit(part.charAt(j));
                    if (d < 0) {
                        return null;
                    }
                    val = (val << 4) | d;
                }
                tmp[count++] = val;
            }
        }
        int[] result = new int[count];
        System.arraycopy(tmp, 0, result, 0, count);
        return result;
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return 10 + (c - 'a');
        }
        if (c >= 'A' && c <= 'F') {
            return 10 + (c - 'A');
        }
        return -1;
    }

    private static String stripBrackets(String host) {
        if (host.length() >= 2 && host.charAt(0) == '[' && host.charAt(host.length() - 1) == ']') {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
