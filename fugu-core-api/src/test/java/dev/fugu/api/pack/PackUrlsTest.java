package dev.fugu.api.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** URL / address rules for LAN-safe resource pack delivery (B-134). */
class PackUrlsTest {
    private static final byte[] SHA = {1, 2, 3, 4};

    private static PackEntry entry(String publicUrl, String lanUrl) {
        return new PackEntry(
                UUID.nameUUIDFromBytes("pack".getBytes()),
                "gacha_tickets",
                "ガチャ券",
                "ガチャチケットの見た目",
                publicUrl,
                lanUrl,
                SHA,
                false);
    }

    @Test
    void detectsLanAndLoopbackUrls() {
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://192.168.11.10:8165/FuguGachaTickets.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://10.0.0.5:8165/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://172.16.4.2:8165/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://172.31.255.1:8165/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://127.0.0.1:8165/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://localhost:8165/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::1]:8165/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://192.168.11.12/pack.zip".replace("http", "https")));
        assertTrue(PackUrls.isLanOrLoopbackUrl(""));
        assertTrue(PackUrls.isLanOrLoopbackUrl(null));
    }

    @Test
    void blocksAdversarialIpv6MappedLinkLocalTrailingDotsCgnatUserinfoAndNonHttp() {
        // Expanded IPv6 loopback and unspecified
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[0:0:0:0:0:0:0:1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::]/p.zip"));
        // Hex and dotted IPv4-mapped IPv6
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::ffff:7f00:1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::ffff:127.0.0.1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::ffff:c0a8:0101]/p.zip"));
        // IPv4-compatible IPv6 (::/96)
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::127.0.0.1]/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::7f00:1]/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::192.168.1.1]/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::10.0.0.1]/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::100.64.0.1]/pack.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[::169.254.1.1]/pack.zip"));
        // Full fe80::/10 link-local range (fe80..febf) + unique-local fc00::/7 + multicast ff00::/8
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[fe90::1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[febf::1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[fc00::1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[fd12:3456:789a::1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[ff02::1]/p.zip"));
        // Trailing dot(s), mixed case, and internal/local domains
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://LOCALHOST./p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://sub.localhost./p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://printer.local./p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://service.internal./p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackHost("LOCALHOST..."));
        // CGNAT & extra reserved IPv4 ranges
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://100.64.0.1/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://100.127.255.254/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://0.0.0.1/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://169.254.169.254/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://192.0.0.1/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://198.18.0.1/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://224.0.0.1/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://240.0.0.1/p.zip"));
        // Userinfo, non-http(s), and invalid IP syntax fail-closed
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://user@example.com/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("ftp://example.com/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("file:///etc/passwd"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("example.com/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://[gggg::1]/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://0177.0.0.1/p.zip"));
        assertTrue(PackUrls.isLanOrLoopbackUrl("http://2130706433/p.zip"));
    }

    @Test
    void keepsPublicUrlsUsable() {
        assertFalse(PackUrls.isLanOrLoopbackUrl("https://media.knt5.com/FuguGachaTickets.zip"));
        assertFalse(PackUrls.isLanOrLoopbackUrl("https://atoms-buy.tun.ply.gg:1234/pack.zip"));
        assertFalse(PackUrls.isLanOrLoopbackUrl("http://172.32.0.1:8165/pack.zip"));
        assertFalse(PackUrls.isLanOrLoopbackUrl("http://8.8.8.8/pack.zip"));
        assertFalse(PackUrls.isLanOrLoopbackUrl("https://[2606:4700:4700::1111]/pack.zip"));
        assertFalse(PackUrls.isLanOrLoopbackUrl("https://[::ffff:8.8.8.8]/pack.zip"));
    }

    @Test
    void classifiesPlayerAddresses() throws Exception {
        assertTrue(PackUrls.isLocalPlayerAddress(InetAddress.getByName("127.0.0.1")));
        assertTrue(PackUrls.isLocalPlayerAddress(InetAddress.getByName("192.168.11.12")));
        assertTrue(PackUrls.isLocalPlayerAddress(InetAddress.getByName("10.1.2.3")));
        assertTrue(PackUrls.isLocalPlayerAddress(InetAddress.getByName("172.20.1.1")));
        assertFalse(PackUrls.isLocalPlayerAddress(InetAddress.getByName("203.0.113.7")));
        assertFalse(PackUrls.isLocalPlayerAddress(null));
    }

    @Test
    void outsidePlayerNeverGetsLanUrl() {
        PackEntry lanOnly = entry("", "http://192.168.11.10:8165/pack.zip");
        assertEquals(Optional.empty(), PackUrls.resolveDeliveryUrl(lanOnly, false));
        assertEquals(
                Optional.of("http://192.168.11.10:8165/pack.zip"),
                PackUrls.resolveDeliveryUrl(lanOnly, true));

        PackEntry lanPublic = entry("http://192.168.11.10:8165/pack.zip", "http://10.0.0.2:8165/pack.zip");
        assertEquals(Optional.empty(), PackUrls.resolveDeliveryUrl(lanPublic, false));
        assertEquals(
                Optional.of("http://192.168.11.10:8165/pack.zip"),
                PackUrls.resolveDeliveryUrl(lanPublic, true));
    }

    @Test
    void publicUrlWinsForEveryoneWhenReachable() {
        PackEntry both =
                entry("https://media.knt5.com/pack.zip", "http://192.168.11.10:8165/pack.zip");
        assertEquals(
                Optional.of("https://media.knt5.com/pack.zip"),
                PackUrls.resolveDeliveryUrl(both, false));
        assertEquals(
                Optional.of("https://media.knt5.com/pack.zip"),
                PackUrls.resolveDeliveryUrl(both, true));
    }

    @Test
    void lanUrlUsedOnlyForLocalPlayerWhenPublicMissing() {
        PackEntry lanFallback =
                entry("", "http://192.168.11.10:8165/pack.zip");
        assertEquals(
                Optional.of("http://192.168.11.10:8165/pack.zip"),
                PackUrls.resolveDeliveryUrl(lanFallback, true));
        assertEquals(Optional.empty(), PackUrls.resolveDeliveryUrl(entry("", ""), true));
    }

    @Test
    void sha1HexIsStableAndCopied() {
        PackEntry e = entry("https://media.knt5.com/pack.zip", "");
        assertEquals("01020304", e.sha1Hex());
        e.sha1()[0] = 99;
        assertEquals("01020304", e.sha1Hex(), "the record must not expose its hash array");
        assertTrue(e.hasSha1());
        assertFalse(new PackEntry(UUID.randomUUID(), "k", "l", "p", "", "", null, false).hasSha1());
    }
}
