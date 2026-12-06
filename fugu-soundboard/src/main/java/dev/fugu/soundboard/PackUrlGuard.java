package dev.fugu.soundboard;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/**
 * LAN-safe URL choice for the standalone (no FuguCore) path (B-134).
 *
 * <p>Same rule as {@code dev.fugu.api.pack.PackUrls}: an outside player only gets a non-blank public
 * URL that is not a LAN / loopback address, and a local player prefers the public URL, then the LAN
 * URL. Kept local because FuguSoundboard does not link FuguCore at compile time.
 */
final class PackUrlGuard {
    private PackUrlGuard() {}

    static String deliveryUrl(String publicUrl, String lanUrl, boolean localPlayer) {
        String pub = publicUrl == null ? "" : publicUrl.trim();
        String lan = lanUrl == null ? "" : lanUrl.trim();
        if (localPlayer) {
            if (!pub.isEmpty()) {
                return pub;
            }
            return lan;
        }
        if (pub.isEmpty() || isLanOrLoopbackUrl(pub)) {
            return "";
        }
        return pub;
    }

    static boolean isLocalAddress(InetAddress address) {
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
        return raw.length == 16 && (raw[0] & 0xfe) == 0xfc;
    }

    static boolean isLanOrLoopbackUrl(String url) {
        if (url == null) {
            return true;
        }
        String value = url.trim();
        if (value.isEmpty() || hasControlOrSpace(value)) {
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

    static boolean isLanOrLoopbackHost(String host) {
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

    static String hostOf(String url) {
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
            // fall through to manual parse
        }
        int scheme = value.indexOf("://");
        String rest = scheme >= 0 ? value.substring(scheme + 3) : value;
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            rest = rest.substring(0, slash);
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
        return rest.isEmpty() ? null : rest.toLowerCase(Locale.ROOT);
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
        if (a == 100 && (b & 0xC0) == 64) {
            return true;
        }
        if (a == 169 && b == 254) {
            return true;
        }
        if (a == 172 && (b & 0xF0) == 16) {
            return true;
        }
        if (a == 192 && b == 0 && c == 0) {
            return true;
        }
        if (a == 192 && b == 168) {
            return true;
        }
        if (a == 198 && (b & 0xFE) == 18) {
            return true;
        }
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
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return true;
        }
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return true;
        }
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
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
            System.arraycopy(rightWords, 0, words, 8 - rightWords.length, rightWords.length);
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
