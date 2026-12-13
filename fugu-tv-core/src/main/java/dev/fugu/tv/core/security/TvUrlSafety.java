package dev.fugu.tv.core.security;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fail-closed HTTPS URL safety checks for Fugu TV.
 *
 * <p>This production code intentionally contains no test-mode relaxation of any kind.
 * DNS is injected through {@link DnsResolver} so unit tests can supply a fake resolver
 * without performing network access, and every resolved address must be a public,
 * routable unicast address.</p>
 */
public final class TvUrlSafety {
    public static final int MAX_REDIRECT_HOPS = 5;
    public static final int DEFAULT_PORT = 443;

    private static final Set<String> RESERVED_SINGLE_NAMES = Set.of(
            "localhost", "localdomain", "metadata", "instance-data", "broadcasthost");
    private static final Set<String> RESERVED_SUFFIXES = Set.of(
            ".localhost", ".local", ".internal", ".localdomain", ".lan", ".home", ".corp");

    private TvUrlSafety() {
    }

    public static URI validateHttpsUrl(String url, DnsResolver dnsResolver) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("URL must not be null or blank");
        }
        if (url.startsWith("-") || url.trim().startsWith("-")) {
            throw new IllegalArgumentException("URL must not start with '-'");
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("URL must not contain whitespace or control characters");
            }
            if (c == '\\') {
                throw new IllegalArgumentException("URL must not contain backslashes");
            }
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed URL", e);
        }
        return validateHttpsUri(uri, dnsResolver);
    }

    public static URI validateHttpsUri(URI uri, DnsResolver dnsResolver) {
        if (uri == null) {
            throw new IllegalArgumentException("URI must not be null");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !scheme.equalsIgnoreCase("https")) {
            throw new IllegalArgumentException("URL scheme must be https");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("URL userinfo is forbidden");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("URL host is required and must be a standard host or IP literal");
        }
        int port = uri.getPort();
        if (port != -1 && port != DEFAULT_PORT) {
            throw new IllegalArgumentException("Only the default HTTPS port 443 is allowed");
        }
        String rawHost = uri.getRawAuthority();
        if (rawHost != null && (rawHost.contains("%25") || rawHost.contains("%3A") || rawHost.contains("%3a"))) {
            throw new IllegalArgumentException("URL host zone/encoded separators are forbidden");
        }

        if (host.contains(":")) {
            // IPv6 literal.
            InetAddress literal = parseIpv6Literal(host);
            if (isForbiddenAddress(literal)) {
                throw new IllegalArgumentException("URL host IP is forbidden: " + host);
            }
            return uri;
        }

        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (normalizedHost.endsWith(".")) {
            normalizedHost = normalizedHost.substring(0, normalizedHost.length() - 1);
            if (normalizedHost.endsWith(".") || normalizedHost.isEmpty()) {
                throw new IllegalArgumentException("URL host is malformed");
            }
        }
        validateHostnameShape(normalizedHost);

        if (isAllNumericLabels(normalizedHost)) {
            InetAddress literal = parseStandardIpv4Literal(normalizedHost);
            if (isForbiddenAddress(literal)) {
                throw new IllegalArgumentException("URL host IP is forbidden: " + normalizedHost);
            }
            return uri;
        }

        if (dnsResolver == null) {
            throw new IllegalArgumentException("A DnsResolver is required to validate a named HTTPS host");
        }
        List<InetAddress> resolved;
        try {
            resolved = dnsResolver.resolve(normalizedHost);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("URL host does not resolve: " + normalizedHost, e);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("URL host resolution failed: " + normalizedHost, e);
        }
        if (resolved == null || resolved.isEmpty()) {
            throw new IllegalArgumentException("URL host resolution returned no addresses: " + normalizedHost);
        }
        for (InetAddress address : resolved) {
            if (address == null || isForbiddenAddress(address)) {
                throw new IllegalArgumentException("URL host resolves to a forbidden address: " + normalizedHost);
            }
        }
        return uri;
    }

    /** Validates one redirect hop. {@code hopIndex} is zero-based; at most {@code maxHops} (max 5) hops are allowed. */
    public static URI validateRedirectHop(URI current, String locationHeader, int hopIndex, int maxHops,
            DnsResolver dnsResolver) {
        if (current == null) {
            throw new IllegalArgumentException("Current URI must not be null");
        }
        if (maxHops <= 0 || maxHops > MAX_REDIRECT_HOPS) {
            throw new IllegalArgumentException("maxHops must be between 1 and " + MAX_REDIRECT_HOPS);
        }
        if (hopIndex < 0 || hopIndex >= maxHops) {
            throw new IllegalArgumentException("Redirect hop limit exceeded");
        }
        if (locationHeader == null || locationHeader.isBlank()) {
            throw new IllegalArgumentException("Redirect location must not be blank");
        }
        if (locationHeader.startsWith("-")) {
            throw new IllegalArgumentException("Redirect location must not start with '-'");
        }
        for (int i = 0; i < locationHeader.length(); i++) {
            char c = locationHeader.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '\\') {
                throw new IllegalArgumentException("Redirect location contains whitespace/control/backslash");
            }
        }
        validateHttpsUri(current, dnsResolver);
        URI resolved;
        try {
            resolved = current.resolve(locationHeader);
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed redirect location", e);
        }
        // validateHttpsUri enforces https on every hop, so an https->http downgrade is rejected here.
        return validateHttpsUri(resolved, dnsResolver);
    }

    public static URI validateRedirectHop(URI current, String locationHeader, DnsResolver dnsResolver) {
        return validateRedirectHop(current, locationHeader, 0, MAX_REDIRECT_HOPS, dnsResolver);
    }

    /**
     * Returns true only for globally routable unicast addresses. Every address returned by DNS
     * must pass this check; a single forbidden address rejects the whole host.
     */
    public static boolean isForbiddenAddress(InetAddress address) {
        if (address == null) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isForbiddenIpv4(bytes);
        }
        if (bytes.length == 16) {
            return isForbiddenIpv6(bytes);
        }
        return true;
    }

    public static boolean isPublicAddress(InetAddress address) {
        return address != null && !isForbiddenAddress(address);
    }

    /** Auxiliary filter only: a content type never authorizes a URL by itself. */
    public static boolean isAllowedDirectMediaContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int semi = normalized.indexOf(';');
        if (semi >= 0) {
            normalized = normalized.substring(0, semi).trim();
        }
        return normalized.equals("video/mp4") || normalized.equals("video/webm");
    }

    private static void validateHostnameShape(String host) {
        if (host.startsWith("-") || host.startsWith(".") || host.contains("..")) {
            throw new IllegalArgumentException("URL host is malformed");
        }
        if (host.contains("_")) {
            throw new IllegalArgumentException("URL host must not contain '_'");
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.';
            if (!ok) {
                throw new IllegalArgumentException("URL host contains a forbidden character");
            }
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                throw new IllegalArgumentException("URL host label is malformed");
            }
        }
        if (host.length() > 253) {
            throw new IllegalArgumentException("URL host is too long");
        }
        if (RESERVED_SINGLE_NAMES.contains(host)) {
            throw new IllegalArgumentException("URL host is a reserved name");
        }
        for (String suffix : RESERVED_SUFFIXES) {
            if (host.endsWith(suffix)) {
                throw new IllegalArgumentException("URL host is a reserved name");
            }
        }
        if (host.equals("metadata.google.internal")) {
            throw new IllegalArgumentException("URL host is a reserved metadata name");
        }
    }

    private static boolean isAllNumericLabels(String host) {
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (!isNumericLabel(label)) {
                return false;
            }
        }
        return labels.length > 0;
    }

    private static boolean isNumericLabel(String label) {
        if (label.isEmpty()) {
            return false;
        }
        String lower = label.toLowerCase(Locale.ROOT);
        if (lower.startsWith("0x")) {
            if (lower.length() <= 2) {
                return false;
            }
            for (int i = 2; i < lower.length(); i++) {
                char c = lower.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                    return false;
                }
            }
            return true;
        }
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static InetAddress parseStandardIpv4Literal(String host) {
        String[] labels = host.split("\\.", -1);
        if (labels.length != 4) {
            throw new IllegalArgumentException(
                    "Non-standard IPv4 literals (single-integer/octal/hex/shortened) are forbidden");
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String label = labels[i];
            if (label.length() > 1 && label.charAt(0) == '0') {
                throw new IllegalArgumentException("Non-standard IPv4 literal with leading zero is forbidden");
            }
            if (!isDecimalLabel(label)) {
                throw new IllegalArgumentException("Non-standard IPv4 literal is forbidden");
            }
            int value;
            try {
                value = Integer.parseInt(label);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Malformed IPv4 literal", e);
            }
            if (value < 0 || value > 255) {
                throw new IllegalArgumentException("IPv4 literal octet out of range");
            }
            bytes[i] = (byte) value;
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Malformed IPv4 literal", e);
        }
    }

    private static boolean isDecimalLabel(String label) {
        if (label.isEmpty()) {
            return false;
        }
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static InetAddress parseIpv6Literal(String host) {
        String candidate = host;
        if (candidate.startsWith("[") && candidate.endsWith("]")) {
            candidate = candidate.substring(1, candidate.length() - 1);
        }
        int zone = candidate.indexOf('%');
        if (zone >= 0) {
            throw new IllegalArgumentException("IPv6 zone identifiers are forbidden");
        }
        return parseIpv6LiteralBytes(candidate);
    }

    /**
     * Parses a textual IPv6 literal (with optional {@code ::} compression and an optional
     * trailing dotted IPv4 tail) without any name resolution. The raw 16-byte form is
     * checked with {@link #isForbiddenIpv6(byte[])} before any {@code InetAddress}
     * conversion, because the JDK collapses IPv4-mapped 16-byte forms to 4-byte
     * {@code Inet4Address} values and the mapped/compatible distinction would be lost.
     */
    private static InetAddress parseIpv6LiteralBytes(String candidate) {
        java.util.List<Integer> groups = new java.util.ArrayList<>(8);
        int compressionIndex = candidate.indexOf("::");
        boolean compressed = compressionIndex >= 0;
        if (compressed && candidate.indexOf("::", compressionIndex + 2) >= 0) {
            throw new IllegalArgumentException("Malformed IPv6 literal: multiple '::'");
        }
        String head = compressed ? candidate.substring(0, compressionIndex) : candidate;
        String tail = compressed ? candidate.substring(compressionIndex + 2) : "";
        java.util.List<Integer> headGroups = parseIpv6Side(head, !compressed);
        java.util.List<Integer> tailGroups = parseIpv6Side(tail, true);
        int explicit = headGroups.size() + tailGroups.size();
        int missingZeros;
        if (compressed) {
            if (explicit >= 8) {
                throw new IllegalArgumentException("Malformed IPv6 literal: too many groups");
            }
            missingZeros = 8 - explicit;
        } else {
            if (explicit != 8) {
                throw new IllegalArgumentException("Malformed IPv6 literal: expected 8 groups");
            }
            missingZeros = 0;
        }
        groups.addAll(headGroups);
        for (int i = 0; i < missingZeros; i++) {
            groups.add(0);
        }
        groups.addAll(tailGroups);
        byte[] bytes = new byte[16];
        for (int i = 0; i < 8; i++) {
            int group = groups.get(i);
            bytes[2 * i] = (byte) (group >> 8);
            bytes[2 * i + 1] = (byte) group;
        }
        if (isForbiddenIpv6(bytes)) {
            throw new IllegalArgumentException("Forbidden IPv6 literal (raw 16-byte check): " + candidate);
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Malformed IPv6 literal", e);
        }
    }

    private static java.util.List<Integer> parseIpv6Side(String side, boolean dottedTailAllowed) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (side.isEmpty()) {
            return out;
        }
        String[] tokens = side.split(":", -1);
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (token.isEmpty()) {
                throw new IllegalArgumentException("Malformed IPv6 literal: empty group");
            }
            if (token.contains(".")) {
                if (!dottedTailAllowed || i != tokens.length - 1) {
                    throw new IllegalArgumentException("Malformed IPv6 literal: misplaced IPv4 tail");
                }
                String[] octets = token.split("\\.", -1);
                if (octets.length != 4) {
                    throw new IllegalArgumentException("Malformed IPv6 literal: bad IPv4 tail");
                }
                int[] values = new int[4];
                for (int o = 0; o < 4; o++) {
                    if (!isDecimalLabel(octets[o]) || octets[o].length() > 3
                            || (octets[o].length() > 1 && octets[o].charAt(0) == '0')) {
                        throw new IllegalArgumentException("Malformed IPv6 literal: bad IPv4 tail octet");
                    }
                    values[o] = Integer.parseInt(octets[o]);
                    if (values[o] > 255) {
                        throw new IllegalArgumentException("Malformed IPv6 literal: IPv4 tail octet out of range");
                    }
                }
                out.add((values[0] << 8) | values[1]);
                out.add((values[2] << 8) | values[3]);
                continue;
            }
            if (token.length() > 4) {
                throw new IllegalArgumentException("Malformed IPv6 literal: group too long");
            }
            int value = 0;
            for (int c = 0; c < token.length(); c++) {
                int digit = Character.digit(token.charAt(c), 16);
                if (digit < 0) {
                    throw new IllegalArgumentException("Malformed IPv6 literal: bad hex group");
                }
                value = (value << 4) | digit;
            }
            out.add(value);
        }
        return out;
    }

    private static boolean isForbiddenIpv4(byte[] b) {
        int a = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        int third = b[2] & 0xFF;
        int d = b[3] & 0xFF;
        if (a == 0) {
            return true; // 0.0.0.0/8 "this host" / unspecified network
        }
        if (a == 10) {
            return true;
        }
        if (a == 100 && (second & 0xC0) == 0x40) {
            return true; // 100.64.0.0/10 CGNAT shared address space
        }
        if (a == 127) {
            return true;
        }
        if (a == 169 && second == 254) {
            return true;
        }
        if (a == 172 && second >= 16 && second <= 31) {
            return true;
        }
        if (a == 192 && second == 0 && third == 0) {
            return true; // 192.0.0.0/24 IETF special-purpose (incl. NAT64/DNS64)
        }
        if (a == 192 && second == 0 && third == 2) {
            return true; // TEST-NET-1 documentation
        }
        if (a == 192 && second == 88 && third == 99) {
            return true; // 6to4 relay anycast (deprecated)
        }
        if (a == 192 && second == 168) {
            return true;
        }
        if (a == 198 && (second == 18 || second == 19)) {
            return true; // 198.18.0.0/15 benchmarking
        }
        if (a == 198 && second == 51 && third == 100) {
            return true; // TEST-NET-2
        }
        if (a == 203 && second == 0 && third == 113) {
            return true; // TEST-NET-3
        }
        if (a >= 224) {
            return true; // multicast (224-239) and reserved/future (240-255, incl broadcast)
        }
        if (a == 255 && second == 255 && third == 255 && d == 255) {
            return true;
        }
        return false;
    }

    private static boolean isForbiddenIpv6(byte[] b) {
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        // IPv4-mapped ::ffff:a.b.c.d and IPv4-compatible ::a.b.c.d forms are rejected categorically.
        boolean firstTenZero = true;
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                firstTenZero = false;
                break;
            }
        }
        if (firstTenZero && b[10] == (byte) 0xFF && b[11] == (byte) 0xFF) {
            return true;
        }
        boolean firstTwelveZero = true;
        for (int i = 0; i < 12; i++) {
            if (b[i] != 0) {
                firstTwelveZero = false;
                break;
            }
        }
        if (firstTwelveZero) {
            return true; // :: , ::1 and compatible forms
        }
        // RFC 2765 IPv4-translated ::ffff:0:0:0/96 (SIIT): ffff in bytes 8..9, then a zero group.
        boolean firstEightZero = true;
        for (int i = 0; i < 8; i++) {
            if (b[i] != 0) {
                firstEightZero = false;
                break;
            }
        }
        if (firstEightZero && b[8] == (byte) 0xFF && b[9] == (byte) 0xFF && b[10] == 0 && b[11] == 0) {
            return true;
        }
        // NAT64 well-known prefix 64:ff9b::/96 embeds an IPv4 address.
        if (b0 == 0x00 && b1 == 0x64 && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B
                && b[4] == 0 && b[5] == 0 && b[6] == 0 && b[7] == 0
                && b[8] == 0 && b[9] == 0 && b[10] == 0 && b[11] == 0) {
            return true;
        }
        // RFC 8215 local-use NAT64 64:ff9b:1::/48.
        if (b0 == 0x00 && b1 == 0x64 && (b[2] & 0xFF) == 0xFF && (b[3] & 0xFF) == 0x9B
                && b[4] == 0 && b[5] == 0x01) {
            return true;
        }
        if (b0 == 0x20 && b1 == 0x02) {
            return true; // 2002::/16 6to4 (embeds an IPv4 address in bits 16..48)
        }
        if (b0 == 0x20 && b1 == 0x01 && b[2] == 0x00 && b[3] == 0x00) {
            return true; // 2001::/32 Teredo (embeds IPv4 in bits 64..96)
        }
        if ((b0 & 0xFE) == 0xFC) {
            return true; // fc00::/7 ULA
        }
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return true; // fe80::/10 link-local
        }
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return true; // fec0::/10 site-local (deprecated)
        }
        if (b0 == 0xFF) {
            return true; // multicast
        }
        if (b0 == 0x20 && b1 == 0x01 && (b[2] & 0xFF) == 0x0D && (b[3] & 0xFF) == 0xB8) {
            return true; // 2001:db8::/32 documentation
        }
        if (b0 == 0x20 && b1 == 0x01 && b[2] == 0x00 && b[3] == 0x02 && b[4] == 0x00 && b[5] == 0x00) {
            return true; // 2001:2::/48 benchmarking (first 48 bits 2001:0002:0000)
        }
        if (b0 == 0x01 && b1 == 0 && b[2] == 0 && b[3] == 0 && b[4] == 0 && b[5] == 0 && b[6] == 0 && b[7] == 0) {
            return true; // 0100::/64 discard-only (first 64 bits)
        }
        return false;
    }
}
