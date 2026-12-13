package dev.fugu.tv.core.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class TvUrlSafetyTest {
    private static InetAddress ip(int a, int b, int c, int d) throws Exception {
        return InetAddress.getByAddress(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d});
    }

    private static InetAddress ip6(int... groups) throws Exception {
        byte[] bytes = new byte[16];
        for (int i = 0; i < 8; i++) {
            bytes[2 * i] = (byte) (groups[i] >> 8);
            bytes[2 * i + 1] = (byte) groups[i];
        }
        return InetAddress.getByAddress(bytes);
    }

    private static DnsResolver resolving(InetAddress... addresses) {
        return host -> List.of(addresses);
    }

    @Test
    void acceptsPublicHttpsWithPublicDns() throws Exception {
        URI uri = TvUrlSafety.validateHttpsUrl("https://media.example.com/watch?v=1",
                resolving(ip(93, 184, 216, 34)));
        assertEquals("media.example.com", uri.getHost());
    }

    @Test
    void acceptsPublicIpv4LiteralWithoutDns() {
        URI uri = TvUrlSafety.validateHttpsUrl("https://93.184.216.34/video.mp4", null);
        assertEquals("93.184.216.34", uri.getHost());
        URI uri443 = TvUrlSafety.validateHttpsUrl("https://93.184.216.34:443/video.mp4", null);
        assertEquals(443, uri443.getPort());
    }

    @Test
    void rejectsNullBlankSpaceControlAndLeadingDash() {
        DnsResolver dns = resolvingPublic();
        assertThrows(IllegalArgumentException.class, () -> TvUrlSafety.validateHttpsUrl(null, dns));
        assertThrows(IllegalArgumentException.class, () -> TvUrlSafety.validateHttpsUrl("", dns));
        assertThrows(IllegalArgumentException.class, () -> TvUrlSafety.validateHttpsUrl("  ", dns));
        assertThrows(IllegalArgumentException.class, () -> TvUrlSafety.validateHttpsUrl("-https://example.com/", dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://example.com/a b", dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://example.com/a\nb", dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://example.com/a\tb", dns));
    }

    @Test
    void rejectsNonHttpsUserinfoAndNon443Port() throws Exception {
        DnsResolver dns = resolving(ip(93, 184, 216, 34));
        assertThrows(IllegalArgumentException.class, () -> TvUrlSafety.validateHttpsUrl("http://example.com/", dns));
        assertThrows(IllegalArgumentException.class, () -> TvUrlSafety.validateHttpsUrl("ftp://example.com/", dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://user:pass@example.com/", dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://example.com:8443/", dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://example.com:80/", dns));
    }

    @Test
    void rejectsReservedHostNames() throws Exception {
        DnsResolver dns = resolving(ip(93, 184, 216, 34));
        for (String host : List.of("localhost", "foo.localhost", "printer.local", "host.internal",
                "metadata.google.internal", "service.localdomain")) {
            assertThrows(IllegalArgumentException.class,
                    () -> TvUrlSafety.validateHttpsUrl("https://" + host + "/", dns), host);
        }
    }

    @Test
    void rejectsNonStandardIpv4Forms() throws Exception {
        DnsResolver dns = resolving(ip(93, 184, 216, 34));
        for (String host : List.of(
                "2130706433", // single integer 127.0.0.1
                "0x7f000001", // hex single integer
                "017700000001", // octal single integer
                "127.1", // shortened
                "127.0.1", // shortened
                "0177.0.0.1", // octal octet
                "0x7f.0.0.1", // hex octet
                "256.0.0.1",
                "1.2.3.4.5")) {
            assertThrows(IllegalArgumentException.class,
                    () -> TvUrlSafety.validateHttpsUrl("https://" + host + "/", dns), host);
        }
    }

    @Test
    void rejectsEveryForbiddenIpv4CategoryFromDns() throws Exception {
        int[][] forbidden = {
                {0, 1, 2, 3}, {10, 0, 0, 5}, {100, 64, 0, 1}, {100, 127, 255, 254},
                {127, 0, 0, 1}, {127, 5, 0, 9}, {169, 254, 1, 1}, {172, 16, 0, 1}, {172, 31, 255, 1},
                {192, 0, 2, 1}, {192, 88, 99, 1}, {192, 168, 1, 1}, {198, 18, 0, 1}, {198, 19, 0, 1},
                {198, 51, 100, 1}, {203, 0, 113, 1}, {224, 0, 0, 1}, {239, 1, 1, 1}, {240, 0, 0, 1},
                {255, 255, 255, 255}};
        for (int[] parts : forbidden) {
            InetAddress address = ip(parts[0], parts[1], parts[2], parts[3]);
            assertTrue(TvUrlSafety.isForbiddenAddress(address), address.toString());
            assertThrows(IllegalArgumentException.class,
                    () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/",
                            resolving(address)));
        }
        // Boundary just outside CGNAT and private ranges is public.
        assertFalse(TvUrlSafety.isForbiddenAddress(ip(100, 63, 0, 1)));
        assertFalse(TvUrlSafety.isForbiddenAddress(ip(100, 128, 0, 1)));
        assertFalse(TvUrlSafety.isForbiddenAddress(ip(172, 15, 0, 1)));
        assertFalse(TvUrlSafety.isForbiddenAddress(ip(172, 32, 0, 1)));
    }

    @Test
    void rejectsForbiddenIpv6CategoriesAndMappedCompatibleForms() throws Exception {
        InetAddress[] forbidden = {
                ip6(0, 0, 0, 0, 0, 0, 0, 0), // ::
                ip6(0, 0, 0, 0, 0, 0, 0, 1), // ::1
                ip6(0xfc00, 0, 0, 0, 0, 0, 0, 1), // ULA
                ip6(0xfd12, 0, 0, 0, 0, 0, 0, 1), // ULA
                ip6(0xfe80, 0, 0, 0, 0, 0, 0, 1), // link-local
                ip6(0xfebf, 0, 0, 0, 0, 0, 0, 1), // link-local /10 edge
                ip6(0xff02, 0, 0, 0, 0, 0, 0, 1), // multicast
                ip6(0x2001, 0x0db8, 0, 0, 0, 0, 0, 1), // documentation
                ip6(0x2001, 0x0002, 0, 0, 0, 0, 0, 1), // benchmarking
                ip6(0, 0, 0, 0, 0, 0, 0x0808, 0x0808), // compatible ::8.8.8.8
        };
        for (InetAddress address : forbidden) {
            assertTrue(TvUrlSafety.isForbiddenAddress(address), address.toString());
            assertThrows(IllegalArgumentException.class,
                    () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/", resolving(address)));
        }
        // Public IPv6 allowed.
        InetAddress pub = ip6(0x2606, 0x2800, 0x220, 1, 0x248, 0x1893, 0x25c8, 0x1946);
        assertFalse(TvUrlSafety.isForbiddenAddress(pub));
        TvUrlSafety.validateHttpsUrl("https://media.example.com/", resolving(pub));

        // Mapped literal in a URL is rejected textually even though Java collapses it to Inet4.
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://[::ffff:8.8.8.8]/", null));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://[::ffff:127.0.0.1]/", null));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://[::8.8.8.8]/", null));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://[::1]/", null));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://[fe80::1]/", null));
        // Public IPv6 literal accepted.
        TvUrlSafety.validateHttpsUrl("https://[2606:2800:21f:cb07:6820:80da:af6b:8b2c]/x", null);
    }

    @Test
    void rejectsIpv6NotationVariantsAndSpecialPrefixesViaRaw16ByteCheck() throws Exception {
        // Notation variants of mapped/translated forms must be rejected from the raw
        // 16-byte value, before the JDK can collapse mapped forms to Inet4Address.
        for (String url : List.of(
                "https://[0:0::ffff:93.184.216.34]/",
                "https://[0000:0000:0000:0000:0000:ffff:5db8:d822]/",
                "https://[0:0::ffff:0:127.0.0.1]/",
                "https://[0000:0000:0000:0000:ffff:0000:7f00:0001]/",
                "https://[64:ff9b:1::1]/",
                "https://[64:ff9b::a00:1]/",
                "https://[2002:7f00:0001::1]/",
                "https://[2001:0::1]/",
                "https://[2001:2::1]/")) {
            assertThrows(IllegalArgumentException.class,
                    () -> TvUrlSafety.validateHttpsUrl(url, null), url);
        }
        // The same special prefixes are forbidden when they arrive as resolved addresses
        // whose 16-byte form is preserved.
        assertTrue(TvUrlSafety.isForbiddenAddress(ip6(0x0064, 0xff9b, 0x0001, 0, 0, 0, 0, 1)));
        assertTrue(TvUrlSafety.isForbiddenAddress(ip6(0x2002, 0x7f00, 0x0001, 0, 0, 0, 0, 1)));
        assertTrue(TvUrlSafety.isForbiddenAddress(ip6(0x2001, 0x0000, 0, 0, 0, 0, 0, 1)));
        assertTrue(TvUrlSafety.isForbiddenAddress(ip6(0, 0, 0, 0, 0xffff, 0, 0x7f00, 1)));
        // 2001:2:1::/48 is outside the 2001:2::/48 benchmarking prefix and stays public.
        assertFalse(TvUrlSafety.isForbiddenAddress(ip6(0x2001, 0x0002, 0x0001, 0, 0, 0, 0, 1)));
    }

    @Test
    void rejectsWhenAnyResolvedAddressIsForbiddenEmptyOrNull() throws Exception {
        InetAddress pub = ip(93, 184, 216, 34);
        InetAddress priv = ip(10, 0, 0, 1);
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/", resolving(pub, priv)));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/", host -> List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/", host -> null));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/", null));
    }

    @Test
    void redirectHopValidationRevalidatesEveryHopAndRejectsDowngradeAndOverflow() throws Exception {
        DnsResolver dns = resolving(ip(93, 184, 216, 34));
        URI current = URI.create("https://media.example.com/a/b");
        URI relative = TvUrlSafety.validateRedirectHop(current, "../c", 0, 5, dns);
        assertEquals("https://media.example.com/c", relative.toString());
        URI absolute = TvUrlSafety.validateRedirectHop(current, "https://media.example.com/final", 4, 5, dns);
        assertEquals("https://media.example.com/final", absolute.toString());
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateRedirectHop(current, "http://media.example.com/final", 0, 5, dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateRedirectHop(current, "https://media.example.com/x", 5, 5, dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateRedirectHop(current, "https://media.example.com/x", 0, 6, dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateRedirectHop(current, "", 0, 5, dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateRedirectHop(current, "https://127.0.0.1/x", 0, 5, dns));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateRedirectHop(current, "-evil", 0, 5, dns));
    }

    @Test
    void loopbackFixtureIsRejectedByProductionValidatorAndNoLoopbackApiExists() {
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl(LoopbackFixtureUrlSupport.loopbackHttpsUrl("/fixture"),
                        LoopbackFixtureUrlSupport.loopbackDnsResolver()));
        assertThrows(IllegalArgumentException.class,
                () -> TvUrlSafety.validateHttpsUrl("https://media.example.com/",
                        LoopbackFixtureUrlSupport.loopbackDnsResolver()));
        assertTrue(LoopbackFixtureUrlSupport.loopbackHttpUrl(8080, "/health").startsWith("http://127.0.0.1:8080/"));

        for (Method method : TvUrlSafety.class.getDeclaredMethods()) {
            String name = method.getName().toLowerCase(Locale.ROOT);
            assertFalse(name.contains("loopback"), "loopback-named method in src/main: " + method);
            assertFalse(name.contains("fixture"), "fixture-named method in src/main: " + method);
            assertFalse(name.contains("testmode"), "test-mode method in src/main: " + method);
            assertFalse(name.contains("allowprivate"), "private-allowance method in src/main: " + method);
            assertFalse(name.contains("allowloopback"), "loopback-allowance method in src/main: " + method);
        }
        for (Field field : TvUrlSafety.class.getDeclaredFields()) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            assertFalse(name.contains("loopback"), "loopback-named field in src/main: " + field);
            assertFalse(name.contains("fixture"), "fixture-named field in src/main: " + field);
            assertFalse(name.contains("testmode"), "test-mode field in src/main: " + field);
        }
    }

    @Test
    void directMediaContentTypeIsOnlyAnAuxiliaryFilter() {
        assertTrue(TvUrlSafety.isAllowedDirectMediaContentType("video/mp4"));
        assertTrue(TvUrlSafety.isAllowedDirectMediaContentType("VIDEO/WEBM; codecs=vp9"));
        assertFalse(TvUrlSafety.isAllowedDirectMediaContentType("video/mpeg"));
        assertFalse(TvUrlSafety.isAllowedDirectMediaContentType("text/html"));
        assertFalse(TvUrlSafety.isAllowedDirectMediaContentType(null));
    }

    private static DnsResolver resolvingPublic() {
        try {
            return resolving(ip(93, 184, 216, 34));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
