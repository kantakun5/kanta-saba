package dev.fugu.media.bridge;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure-Java validation of {@code public-gateway-url} for external player reachability
 * and non-MOD browser fallback links. Performs zero DNS resolution.
 */
public final class PublicGatewayUrlValidator {
    private PublicGatewayUrlValidator() {}

    public static boolean isSafePublicGatewayUrl(String rawUrl) {
        Optional<String> accepted = GatewayOrigin.accept(rawUrl);
        if (accepted.isEmpty()) {
            return false;
        }
        String normalized = accepted.get();
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (RuntimeException ex) {
            return false;
        }
        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            return false;
        }
        return !isLoopbackOrLanUrl(normalized);
    }

    public static boolean isLoopbackOrLanUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return true;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
                return true;
            }
            String host = uri.getHost();
            return isLoopbackOrLanHost(host);
        } catch (RuntimeException ex) {
            return true;
        }
    }

    public static boolean isLoopbackOrLanHost(String rawHost) {
        if (rawHost == null || rawHost.isBlank()) {
            return true;
        }
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            if (host.length() <= 2) {
                return true;
            }
            host = host.substring(1, host.length() - 1);
        }
        if (host.indexOf('%') >= 0) {
            // Scoped IPv6 zone IDs are link-local/interface-local.
            return true;
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty()) {
            return true;
        }
        if (host.equals("localhost")
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")
                || host.endsWith(".localdomain")) {
            return true;
        }

        if (host.indexOf(':') >= 0) {
            byte[] ipv6 = parseIpv6(host);
            return ipv6 == null || isBlockedIpv6(ipv6);
        }

        int[] ipv4 = parseIpv4(host);
        if (ipv4 != null) {
            return isBlockedIpv4(ipv4[0], ipv4[1], ipv4[2], ipv4[3]);
        }
        // Reject integer/hex/octal obfuscated IP literals (no DNS resolution, fail-closed).
        if (looksLikeNonDecimalNumericIp(host)) {
            return true;
        }
        return false;
    }

    private static boolean looksLikeNonDecimalNumericIp(String host) {
        if (host.startsWith("0x") || host.matches("^[0-9]+$")) {
            return true;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length >= 2 && parts.length <= 4) {
            boolean allNumericish = true;
            for (String part : parts) {
                if (part.isEmpty()) {
                    return true;
                }
                if (!part.matches("^(0x[0-9a-f]+|[0-9]+)$")) {
                    allNumericish = false;
                    break;
                }
            }
            return allNumericish;
        }
        return false;
    }

    static int[] parseIpv4(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] out = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) {
                return null;
            }
            if (p.length() > 1 && p.charAt(0) == '0') {
                // Octal/ambiguous leading-zero IPv4 octet: handled as non-decimal numeric IP -> blocked.
                return null;
            }
            int val = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                val = val * 10 + (c - '0');
            }
            if (val < 0 || val > 255) {
                return null;
            }
            out[i] = val;
        }
        return out;
    }

    static boolean isBlockedIpv4(int a, int b, int c, int d) {
        if (a == 0 || a == 10 || a == 127) {
            return true;
        }
        if (a == 100 && b >= 64 && b <= 127) {
            // RFC 6598 CGNAT 100.64.0.0/10
            return true;
        }
        if (a == 169 && b == 254) {
            // RFC 3927 link-local
            return true;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            // RFC 1918
            return true;
        }
        if (a == 192 && b == 168) {
            // RFC 1918
            return true;
        }
        if (a == 192 && b == 0 && (c == 0 || c == 2)) {
            return true;
        }
        if (a == 198 && (b == 18 || b == 19)) {
            return true;
        }
        if (a == 198 && b == 51 && c == 100) {
            return true;
        }
        if (a == 203 && b == 0 && c == 113) {
            return true;
        }
        // Multicast (224.0.0.0/4) and Reserved/Broadcast (240.0.0.0/4)
        return a >= 224;
    }

    static byte[] parseIpv6(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int doubleColon = raw.indexOf("::");
        if (doubleColon >= 0 && raw.indexOf("::", doubleColon + 2) >= 0) {
            return null;
        }
        String leftPart = doubleColon >= 0 ? raw.substring(0, doubleColon) : raw;
        String rightPart = doubleColon >= 0 ? raw.substring(doubleColon + 2) : null;

        int[] leftGroups = parseIpv6Side(leftPart, doubleColon < 0);
        if (leftGroups == null) {
            return null;
        }
        int[] rightGroups;
        if (rightPart == null) {
            rightGroups = new int[0];
        } else {
            rightGroups = parseIpv6Side(rightPart, true);
            if (rightGroups == null) {
                return null;
            }
        }

        int totalGroups = leftGroups.length + rightGroups.length;
        if (doubleColon < 0) {
            if (totalGroups != 8) {
                return null;
            }
        } else if (totalGroups >= 8) {
            return null;
        }

        byte[] out = new byte[16];
        int pos = 0;
        for (int g : leftGroups) {
            out[pos++] = (byte) ((g >>> 8) & 0xFF);
            out[pos++] = (byte) (g & 0xFF);
        }
        int zeros = 8 - totalGroups;
        pos += zeros * 2;
        for (int g : rightGroups) {
            out[pos++] = (byte) ((g >>> 8) & 0xFF);
            out[pos++] = (byte) (g & 0xFF);
        }
        return out;
    }

    private static int[] parseIpv6Side(String side, boolean allowIpv4Tail) {
        if (side.isEmpty()) {
            return new int[0];
        }
        String[] tokens = side.split(":", -1);
        int extraGroups = 0;
        int[] tailIpv4 = null;
        int hexCount = tokens.length;
        if (tokens[tokens.length - 1].indexOf('.') >= 0) {
            if (!allowIpv4Tail) {
                return null;
            }
            tailIpv4 = parseIpv4(tokens[tokens.length - 1]);
            if (tailIpv4 == null) {
                return null;
            }
            hexCount--;
            extraGroups = 2;
        }
        int[] groups = new int[hexCount + extraGroups];
        for (int i = 0; i < hexCount; i++) {
            String t = tokens[i];
            if (t.isEmpty() || t.length() > 4) {
                return null;
            }
            int val = 0;
            for (int j = 0; j < t.length(); j++) {
                int d = Character.digit(t.charAt(j), 16);
                if (d < 0) {
                    return null;
                }
                val = (val << 4) | d;
            }
            groups[i] = val;
        }
        if (tailIpv4 != null) {
            groups[hexCount] = (tailIpv4[0] << 8) | tailIpv4[1];
            groups[hexCount + 1] = (tailIpv4[2] << 8) | tailIpv4[3];
        }
        return groups;
    }

    static boolean isBlockedIpv6(byte[] addr) {
        if (addr == null || addr.length != 16) {
            return true;
        }
        boolean first12Zero = true;
        for (int i = 0; i < 12; i++) {
            if (addr[i] != 0) {
                first12Zero = false;
                break;
            }
        }
        if (first12Zero) {
            // :: (unspecified), ::1 (loopback), or IPv4-compatible ::a.b.c.d
            boolean last4Zero = addr[12] == 0 && addr[13] == 0 && addr[14] == 0 && addr[15] == 0;
            boolean isLoopback = addr[12] == 0 && addr[13] == 0 && addr[14] == 0 && addr[15] == 1;
            if (last4Zero || isLoopback) {
                return true;
            }
            return isBlockedIpv4(
                    addr[12] & 0xFF, addr[13] & 0xFF, addr[14] & 0xFF, addr[15] & 0xFF);
        }
        // IPv4-mapped ::ffff:0:0/96
        boolean first10Zero = true;
        for (int i = 0; i < 10; i++) {
            if (addr[i] != 0) {
                first10Zero = false;
                break;
            }
        }
        if (first10Zero && (addr[10] & 0xFF) == 0xFF && (addr[11] & 0xFF) == 0xFF) {
            return isBlockedIpv4(
                    addr[12] & 0xFF, addr[13] & 0xFF, addr[14] & 0xFF, addr[15] & 0xFF);
        }
        int b0 = addr[0] & 0xFF;
        int b1 = addr[1] & 0xFF;
        // Unique Local Address fc00::/7
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
        // Link-local fe80::/10 (fe80..febf)
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return true;
        }
        // Deprecated site-local fec0::/10
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return true;
        }
        // Multicast ff00::/8
        if (b0 == 0xFF) {
            return true;
        }
        // Documentation 2001:db8::/32
        return b0 == 0x20 && b1 == 0x01 && (addr[2] & 0xFF) == 0x0D && (addr[3] & 0xFF) == 0xB8;
    }

    /**
     * Returns a clear Japanese/English startup warning if {@code public-gateway-url} is blank,
     * malformed, or points to loopback/LAN/CGNAT so it cannot reach external players.
     */
    public static Optional<String> startupWarning(
            String configuredPublicGatewayUrl, String effectiveGatewayUrl) {
        String configured =
                configuredPublicGatewayUrl == null ? "" : configuredPublicGatewayUrl.trim();
        if (configured.isEmpty()) {
            if (effectiveGatewayUrl == null
                    || effectiveGatewayUrl.isBlank()
                    || isLoopbackOrLanUrl(effectiveGatewayUrl)) {
                return Optional.of(
                        "public-gateway-url が空です (effective="
                                + effectiveGatewayUrl
                                + ") — loopback/LAN のため外部プレイヤーに画像/音声が届きません。公開 URL を設定してください。");
            }
            return Optional.of(
                    "public-gateway-url が未設定です (fallback="
                            + effectiveGatewayUrl
                            + ")。外部プレイヤー向けに public-gateway-url を明示設定してください。");
        }
        if (!isSafePublicGatewayUrl(configured)) {
            if (GatewayOrigin.accept(configured).isEmpty()) {
                return Optional.of(
                        "public-gateway-url が不正な http(s) origin です (value="
                                + configured
                                + ") — 外部プレイヤーへ公開 URL を送信できません。");
            }
            return Optional.of(
                    "public-gateway-url が loopback/LAN アドレスです ("
                            + configured
                            + ") — 外部プレイヤーへ届きません。公開トンネル等の URL を設定してください。");
        }
        return Optional.empty();
    }
}
