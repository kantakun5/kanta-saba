package dev.fugu.jukebox.core.security;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SSRF defense and URL/host/IP safety validator (JB-01).
 * Enforces http/https only, rejects userinfo/control chars/leading '-', rejects non-standard
 * IP literals (octal/hex/decimal integer/shorthand), resolves DNS and validates ALL returned
 * InetAddresses against loopback, private, link-local, CGNAT, metadata, multicast, unspecified,
 * and IPv4-mapped/compatible IPv6 blocks.
 */
public final class UrlSafety {
    @FunctionalInterface
    public interface DnsResolver {
        InetAddress[] resolveAll(String host) throws UnknownHostException;
    }

    public static final DnsResolver SYSTEM_DNS = InetAddress::getAllByName;

    public record ValidationResult(
            boolean safe,
            URI uri,
            String host,
            int port,
            List<InetAddress> resolvedAddresses,
            String error
    ) {
        public static ValidationResult ok(URI uri, String host, int port, List<InetAddress> addresses) {
            return new ValidationResult(true, uri, host, port, List.copyOf(addresses), "");
        }

        public static ValidationResult fail(String error) {
            return new ValidationResult(false, null, "", -1, List.of(), error);
        }
    }

    private static final Pattern NUMERIC_OR_HEX_LABEL = Pattern.compile("^(?:[0-9]+|0[xX][0-9a-fA-F]+)$");
    private static final Pattern STRICT_DECIMAL_OCTET = Pattern.compile("^(?:0|[1-9][0-9]{0,2})$");
    private static final Set<String> BLOCKED_LOCAL_HOSTNAMES = Set.of(
            "localhost",
            "localhost.localdomain",
            "ip6-localhost",
            "ip6-loopback",
            "metadata",
            "metadata.google.internal",
            "metadata.goog"
    );

    private UrlSafety() {
    }

    public static ValidationResult validateUrl(String url) {
        return validateUrl(url, null, SYSTEM_DNS);
    }

    public static ValidationResult validateUrl(String url, Collection<String> allowedDomainsOrNull) {
        return validateUrl(url, allowedDomainsOrNull, SYSTEM_DNS);
    }

    public static ValidationResult validateUrl(
            String url,
            Collection<String> allowedDomainsOrNull,
            DnsResolver resolver
    ) {
        if (url == null || url.isBlank()) {
            return ValidationResult.fail("blank_url");
        }
        if (url.startsWith("-")) {
            return ValidationResult.fail("leading_dash");
        }
        for (int i = 0; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                return ValidationResult.fail("control_or_whitespace_char");
            }
        }

        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            return ValidationResult.fail("invalid_uri_syntax");
        }

        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            return ValidationResult.fail("disallowed_scheme");
        }
        if (uri.getRawUserInfo() != null) {
            return ValidationResult.fail("userinfo_disallowed");
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null || rawAuthority.isEmpty() || rawAuthority.indexOf('@') >= 0) {
            return ValidationResult.fail("invalid_authority");
        }

        String host = extractHost(uri, rawAuthority);
        if (host == null || host.isEmpty()) {
            return ValidationResult.fail("missing_host");
        }

        int port = uri.getPort();
        if (port == 0 || port > 65535 || port < -1) {
            return ValidationResult.fail("invalid_port");
        }
        int effectivePort = port == -1 ? (scheme.equalsIgnoreCase("https") ? 443 : 80) : port;

        if (allowedDomainsOrNull != null && !allowedDomainsOrNull.isEmpty() && !isHostAllowed(host, allowedDomainsOrNull)) {
            return ValidationResult.fail("host_not_in_allowlist");
        }

        try {
            List<InetAddress> addresses = resolveAndValidateHost(host, resolver != null ? resolver : SYSTEM_DNS);
            return ValidationResult.ok(uri, host, effectivePort, addresses);
        } catch (IllegalArgumentException e) {
            return ValidationResult.fail(e.getMessage());
        }
    }

    /**
     * Validates host syntax (rejecting non-standard IP literals and local hostnames),
     * resolves DNS, and checks ALL returned InetAddresses.
     * Throws IllegalArgumentException if blocked or unresolvable.
     */
    public static List<InetAddress> resolveAndValidateHost(String rawHost, DnsResolver resolver) {
        if (rawHost == null || rawHost.isBlank()) {
            throw new IllegalArgumentException("blank_host");
        }
        String host = rawHost.trim();
        if (host.startsWith("-")) {
            throw new IllegalArgumentException("leading_dash_host");
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == '@' || c == '/' || c == '\\') {
                throw new IllegalArgumentException("invalid_host_char");
            }
        }

        // Unbracket IPv6 literal if wrapped in [ ... ]
        String unbracketed = host;
        if (host.startsWith("[") && host.endsWith("]")) {
            unbracketed = host.substring(1, host.length() - 1);
        } else if (host.startsWith("[") || host.endsWith("]")) {
            throw new IllegalArgumentException("malformed_ipv6_brackets");
        }

        // IPv6 literal path (never hits DNS)
        if (unbracketed.indexOf(':') >= 0) {
            if (unbracketed.indexOf('%') >= 0) {
                throw new IllegalArgumentException("ipv6_zone_id_disallowed");
            }
            byte[] v6 = parseIpv6Literal(unbracketed);
            if (v6 == null) {
                throw new IllegalArgumentException("invalid_ipv6_literal");
            }
            if (isBlockedIpv6Bytes(v6)) {
                throw new IllegalArgumentException("blocked_ipv6_address");
            }
            try {
                return List.of(InetAddress.getByAddress(unbracketed, v6));
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("invalid_ipv6_literal");
            }
        }

        String normalizedHost = stripTrailingDot(unbracketed).toLowerCase(Locale.ROOT);
        if (normalizedHost.isEmpty()) {
            throw new IllegalArgumentException("empty_host");
        }
        if (isBlockedLocalHostname(normalizedHost)) {
            throw new IllegalArgumentException("blocked_local_hostname");
        }

        // Detect numeric/octal/hex/shorthand IPv4 literals
        String[] labels = unbracketed.split("\\.", -1);
        boolean allNumericOrHex = labels.length > 0;
        for (String label : labels) {
            if (label.isEmpty() || !NUMERIC_OR_HEX_LABEL.matcher(label).matches()) {
                allNumericOrHex = false;
                break;
            }
        }
        if (allNumericOrHex) {
            byte[] ipv4 = parseStrictCanonicalIpv4(labels);
            if (ipv4 == null) {
                throw new IllegalArgumentException("non_standard_ip_literal");
            }
            if (isBlockedIpv4Bytes(ipv4[0] & 0xFF, ipv4[1] & 0xFF, ipv4[2] & 0xFF, ipv4[3] & 0xFF)) {
                throw new IllegalArgumentException("blocked_ipv4_address");
            }
            try {
                return List.of(InetAddress.getByAddress(unbracketed, ipv4));
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("invalid_ipv4_literal");
            }
        }

        // Regular hostname: resolve ALL DNS records and check EVERY single IP
        DnsResolver effectiveResolver = resolver != null ? resolver : SYSTEM_DNS;
        InetAddress[] resolved;
        try {
            resolved = effectiveResolver.resolveAll(normalizedHost);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("dns_resolution_failed");
        }
        if (resolved == null || resolved.length == 0) {
            throw new IllegalArgumentException("dns_empty_result");
        }
        List<InetAddress> validated = new ArrayList<>(resolved.length);
        for (InetAddress addr : resolved) {
            if (addr == null || isBlockedAddress(addr)) {
                throw new IllegalArgumentException("blocked_resolved_address");
            }
            validated.add(addr);
        }
        return Collections.unmodifiableList(validated);
    }

    public static boolean isHostAllowed(String rawHost, Collection<String> allowedDomains) {
        if (rawHost == null || rawHost.isBlank() || allowedDomains == null || allowedDomains.isEmpty()) {
            return false;
        }
        String host = rawHost.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        host = stripTrailingDot(host).toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            return false;
        }
        for (String rawDomain : allowedDomains) {
            if (rawDomain == null || rawDomain.isBlank()) {
                continue;
            }
            String domain = stripTrailingDot(rawDomain.trim()).toLowerCase(Locale.ROOT);
            if (domain.startsWith(".")) {
                domain = domain.substring(1);
            }
            if (domain.isEmpty()) {
                continue;
            }
            if (host.equals(domain) || host.endsWith("." + domain)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isBlockedAddress(InetAddress address) {
        if (address == null) {
            return true;
        }
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isBlockedIpv4Bytes(raw[0] & 0xFF, raw[1] & 0xFF, raw[2] & 0xFF, raw[3] & 0xFF);
        }
        if (raw.length == 16) {
            return isBlockedIpv6Bytes(raw);
        }
        return true;
    }

    static boolean isBlockedIpv4Bytes(int b0, int b1, int b2, int b3) {
        if (b0 == 0) return true;                                        // 0.0.0.0/8 unspecified
        if (b0 == 10) return true;                                       // 10.0.0.0/8 RFC 1918
        if (b0 == 100 && (b1 & 0xC0) == 64) return true;                 // 100.64.0.0/10 CGNAT
        if (b0 == 127) return true;                                      // 127.0.0.0/8 loopback
        if (b0 == 169 && b1 == 254) return true;                         // 169.254.0.0/16 link-local & cloud metadata
        if (b0 == 172 && (b1 & 0xF0) == 16) return true;                 // 172.16.0.0/12 RFC 1918
        if (b0 == 192 && b1 == 0 && b2 == 0) return true;                // 192.0.0.0/24 IETF protocol
        if (b0 == 192 && b1 == 168) return true;                         // 192.168.0.0/16 RFC 1918
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true;            // 198.18.0.0/15 benchmarking
        if ((b0 & 0xF0) == 0xE0) return true;                            // 224.0.0.0/4 multicast
        if ((b0 & 0xF0) == 0xF0) return true;                            // 240.0.0.0/4 reserved & 255.255.255.255
        return false;
    }

    static boolean isBlockedIpv6Bytes(byte[] b) {
        if (b == null || b.length != 16) {
            return true;
        }
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        int b2 = b[2] & 0xFF;
        int b3 = b[3] & 0xFF;

        // Unspecified :: and loopback ::1
        boolean first15Zero = true;
        for (int i = 0; i < 15; i++) {
            if (b[i] != 0) {
                first15Zero = false;
                break;
            }
        }
        if (first15Zero && (b[15] == 0 || b[15] == 1)) {
            return true;
        }

        // fc00::/7 Unique Local (includes AWS IMDS fd00:ec2::254)
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
        // fe80::/10 Link-local
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) {
            return true;
        }
        // fec0::/10 deprecated site-local
        if (b0 == 0xFE && (b1 & 0xC0) == 0xC0) {
            return true;
        }
        // ff00::/8 Multicast
        if (b0 == 0xFF) {
            return true;
        }

        // IPv4-mapped ::ffff:0:0/96 -> check embedded IPv4
        if (allZero(b, 0, 10) && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
            return isBlockedIpv4Bytes(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        // IPv4-translated ::ffff:0:0:0/96 -> check embedded IPv4
        if (allZero(b, 0, 8) && (b[8] & 0xFF) == 0xFF && (b[9] & 0xFF) == 0xFF && b[10] == 0 && b[11] == 0) {
            return isBlockedIpv4Bytes(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        // IPv4-compatible ::/96 -> check embedded IPv4
        if (allZero(b, 0, 12)) {
            return isBlockedIpv4Bytes(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        // NAT64 well-known prefix 64:ff9b::/96 -> check embedded IPv4
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B && allZero(b, 4, 12)) {
            return isBlockedIpv4Bytes(b[12] & 0xFF, b[13] & 0xFF, b[14] & 0xFF, b[15] & 0xFF);
        }
        // 6to4 2002::/16 -> check embedded IPv4
        if (b0 == 0x20 && b1 == 0x02) {
            return isBlockedIpv4Bytes(b[2] & 0xFF, b[3] & 0xFF, b[4] & 0xFF, b[5] & 0xFF);
        }
        // Teredo 2001:0000::/32 -> block tunneling prefix
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
            return true;
        }
        return false;
    }

    private static boolean allZero(byte[] b, int fromInclusive, int toExclusive) {
        for (int i = fromInclusive; i < toExclusive; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String extractHost(URI uri, String rawAuthority) {
        String host = uri.getHost();
        if (host != null && !host.isEmpty()) {
            return host;
        }
        // URI.getHost() can return null for hosts containing underscores or non-standard syntax; parse rawAuthority
        if (rawAuthority.startsWith("[")) {
            int close = rawAuthority.indexOf(']');
            if (close <= 1) {
                return null;
            }
            return rawAuthority.substring(0, close + 1);
        }
        int colon = rawAuthority.indexOf(':');
        return colon >= 0 ? rawAuthority.substring(0, colon) : rawAuthority;
    }

    private static boolean isBlockedLocalHostname(String lowerHost) {
        if (BLOCKED_LOCAL_HOSTNAMES.contains(lowerHost)) {
            return true;
        }
        return lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")
                || lowerHost.endsWith(".localdomain");
    }

    private static String stripTrailingDot(String host) {
        if (host.endsWith(".")) {
            return host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static byte[] parseStrictCanonicalIpv4(String[] labels) {
        if (labels.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            if (!STRICT_DECIMAL_OCTET.matcher(labels[i]).matches()) {
                return null;
            }
            int val = Integer.parseInt(labels[i]);
            if (val < 0 || val > 255) {
                return null;
            }
            out[i] = (byte) val;
        }
        return out;
    }

    /**
     * Pure-Java RFC 4291 IPv6 literal parser (supporting :: compression and trailing dotted IPv4).
     */
    static byte[] parseIpv6Literal(String literal) {
        if (literal == null || literal.isEmpty()) {
            return null;
        }
        String input = literal;
        byte[] trailingV4 = null;
        int lastColon = input.lastIndexOf(':');
        if (lastColon >= 0 && input.indexOf('.', lastColon) >= 0) {
            String v4Part = input.substring(lastColon + 1);
            String[] v4Labels = v4Part.split("\\.", -1);
            trailingV4 = parseStrictCanonicalIpv4(v4Labels);
            if (trailingV4 == null) {
                return null;
            }
            input = literal.substring(0, lastColon) + ":0:0";
        }

        int doubleColon = input.indexOf("::");
        if (doubleColon >= 0 && input.indexOf("::", doubleColon + 2) >= 0) {
            return null; // multiple :: not allowed
        }

        int[] groups = new int[8];
        if (doubleColon < 0) {
            String[] parts = input.split(":", -1);
            if (parts.length != 8) {
                return null;
            }
            for (int i = 0; i < 8; i++) {
                int g = parseHexGroup(parts[i]);
                if (g < 0) return null;
                groups[i] = g;
            }
        } else {
            String leftStr = input.substring(0, doubleColon);
            String rightStr = input.substring(doubleColon + 2);
            String[] leftParts = leftStr.isEmpty() ? new String[0] : leftStr.split(":", -1);
            String[] rightParts = rightStr.isEmpty() ? new String[0] : rightStr.split(":", -1);
            if (leftParts.length + rightParts.length >= 8) {
                return null;
            }
            for (int i = 0; i < leftParts.length; i++) {
                int g = parseHexGroup(leftParts[i]);
                if (g < 0) return null;
                groups[i] = g;
            }
            int rightStart = 8 - rightParts.length;
            for (int i = 0; i < rightParts.length; i++) {
                int g = parseHexGroup(rightParts[i]);
                if (g < 0) return null;
                groups[rightStart + i] = g;
            }
        }

        byte[] out = new byte[16];
        for (int i = 0; i < 8; i++) {
            out[i * 2] = (byte) ((groups[i] >>> 8) & 0xFF);
            out[i * 2 + 1] = (byte) (groups[i] & 0xFF);
        }
        if (trailingV4 != null) {
            System.arraycopy(trailingV4, 0, out, 12, 4);
        }
        return out;
    }

    private static int parseHexGroup(String part) {
        if (part.isEmpty() || part.length() > 4) {
            return -1;
        }
        int value = 0;
        for (int i = 0; i < part.length(); i++) {
            int d = Character.digit(part.charAt(i), 16);
            if (d < 0) {
                return -1;
            }
            value = (value << 4) | d;
        }
        return value;
    }
}
