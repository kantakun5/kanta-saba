package dev.fugu.tv.core.security;

import java.net.InetAddress;
import java.util.List;

/**
 * Test-only loopback fixture support. This class lives exclusively under
 * {@code src/test}: production code in {@code src/main} has no loopback allowance,
 * no test flag, and {@link TvUrlSafety} rejects every URL this helper produces.
 * The helper exists so offline tests can describe a loopback fixture endpoint
 * (and prove the production validator refuses it) without any network access.
 */
final class LoopbackFixtureUrlSupport {
    static final String FIXTURE_HOST = "fixture.localhost";

    private LoopbackFixtureUrlSupport() {
    }

    static DnsResolver loopbackDnsResolver() {
        return host -> List.of(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    }

    static String loopbackHttpUrl(int port, String path) {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("port out of range");
        }
        if (path == null || path.contains(" ") || path.contains("\n") || path.contains("\r")) {
            throw new IllegalArgumentException("path is invalid");
        }
        String suffix = path.startsWith("/") ? path : "/" + path;
        return "http://127.0.0.1:" + port + suffix;
    }

    static String loopbackHttpsUrl(String path) {
        String suffix = path == null || path.isEmpty() ? "/" : (path.startsWith("/") ? path : "/" + path);
        return "https://127.0.0.1" + suffix;
    }
}
