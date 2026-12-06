package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PublicGatewayUrlValidatorTest {
    @Test
    void warnsWhenPublicGatewayUrlIsEmptyOrLoopbackOrRfc1918() {
        assertTrue(PublicGatewayUrlValidator.startupWarning("", "http://127.0.0.1:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning(null, "http://127.0.0.1:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning("http://127.0.0.1:8787", "http://127.0.0.1:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning("http://localhost:8787", "http://localhost:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning("http://192.168.11.10:8787", "http://192.168.11.10:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning("http://10.0.0.5:8787", "http://10.0.0.5:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning("http://172.16.0.1:8787", "http://172.16.0.1:8787").isPresent());
        assertTrue(PublicGatewayUrlValidator.startupWarning("http://172.31.255.1:8787", "http://172.31.255.1:8787").isPresent());
    }

    @Test
    void acceptsValidPublicNonLoopbackUrlsWithoutWarning() {
        assertTrue(PublicGatewayUrlValidator.startupWarning(
                "https://media.example.com", "https://media.example.com").isEmpty());
        assertTrue(PublicGatewayUrlValidator.startupWarning(
                "http://practically-terrier.tun.ply.gg:58136", "http://practically-terrier.tun.ply.gg:58136").isEmpty());
        assertTrue(PublicGatewayUrlValidator.isSafePublicGatewayUrl("https://media.example.com"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://127.0.0.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://192.168.0.2:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://172.20.1.5:8787"));
        assertTrue(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://172.32.0.1:8787"));
    }

    @Test
    void blocksAdversarialIpv4Ipv6TrailingDotAndUserinfoVariantsWithoutDns() {
        // Trailing-dot & case normalization
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://LOCALHOST.:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://localhost.:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("https://sub.LOCALHOST.:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("https://printer.local.:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://127.0.0.1.:8787"));

        // IPv6 loopback, unspecified, IPv4-mapped (dotted & hex), IPv4-compatible
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[0:0:0:0:0:0:0:1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::ffff:127.0.0.1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::ffff:7f00:1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::FFFF:7F00:1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::ffff:192.168.1.10]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::ffff:10.0.0.1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::ffff:169.254.169.254]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::ffff:100.64.0.1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[::127.0.0.1]:8787"));

        // Full fe80::/10 link-local range & fc00::/7 ULA & zone IDs & multicast
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[fe80::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[fe90::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[fea0::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[febf::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[fe80::1%25eth0]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[fc00::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[fd12:3456:789a::1]:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[ff02::1]:8787"));

        // CGNAT 100.64.0.0/10, Link-local 169.254.0.0/16, 0.0.0.0/8, 127.0.0.0/8, multicast/reserved
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://100.64.0.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://100.127.255.254:8787"));
        assertTrue(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://100.63.255.254:8787"));
        assertTrue(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://100.128.0.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://169.254.169.254:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://0.0.0.0:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://0.1.2.3:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://127.255.255.254:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://224.0.0.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://240.0.0.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://255.255.255.255:8787"));

        // Obfuscated numeric IPs and userinfo
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://2130706433:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://0x7f000001:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://0177.0.0.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://127.1:8787"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("https://user:pass@media.example.com"));
        assertFalse(PublicGatewayUrlValidator.isSafePublicGatewayUrl("https://media.example.com@127.0.0.1:8787"));

        // Public IPv4 & IPv6 literals remain allowed
        assertTrue(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://1.1.1.1:8787"));
        assertTrue(PublicGatewayUrlValidator.isSafePublicGatewayUrl("http://[2606:4700:4700::1111]:8787"));
    }
}
