package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Coordinator hand-off for the custom sound pack (B-134). */
final class SoundboardPackCoordinatorTest {
    private static final String LAN = "http://192.168.11.10:8167/FuguSoundboardPack.zip";
    private static final String PUB = "https://media.knt5.com/FuguSoundboardPack.zip";

    @Test
    void coordinatorKeyAndJapaneseLabelsAreStable() {
        assertEquals("soundboard", ResourcePackHost.PACK_KEY);
        assertEquals("角笛カスタム音", ResourcePackHost.PACK_LABEL);
        assertEquals("角笛で鳴らす Discord 取り込み音", ResourcePackHost.PACK_PURPOSE);
    }

    @Test
    void outsidePlayerNeverSeesTheLanUrl() {
        assertEquals("", ResourcePackHost.deliveryUrl("", LAN, false));
        assertEquals(LAN, ResourcePackHost.deliveryUrl("", LAN, true));
        assertEquals("", ResourcePackHost.deliveryUrl(LAN, LAN, false));
    }

    @Test
    void blocksAdversarialUrlsForOutsidePlayers() {
        String[] blocked =
                new String[] {
                    "http://[0:0:0:0:0:0:0:1]/p.zip",
                    "http://[::ffff:7f00:1]/p.zip",
                    "http://[::ffff:127.0.0.1]/p.zip",
                    "http://[::127.0.0.1]/pack.zip",
                    "http://[::7f00:1]/pack.zip",
                    "http://[::192.168.1.1]/pack.zip",
                    "http://[::10.0.0.1]/pack.zip",
                    "http://[::100.64.0.1]/pack.zip",
                    "http://[::169.254.1.1]/pack.zip",
                    "http://[fe90::1]/p.zip",
                    "http://[febf::1]/p.zip",
                    "http://[fc00::1]/p.zip",
                    "http://LOCALHOST./p.zip",
                    "http://100.64.0.1/p.zip",
                    "http://user@example.com/p.zip",
                    "http://service.internal./p.zip",
                    "ftp://example.com/p.zip",
                    "http://[gggg::1]/p.zip"
                };
        for (String url : blocked) {
            assertTrue(PackUrlGuard.isLanOrLoopbackUrl(url), () -> "expected blocked: " + url);
            assertEquals("", ResourcePackHost.deliveryUrl(url, LAN, false), () -> "expected empty delivery for " + url);
        }
        assertFalse(PackUrlGuard.isLanOrLoopbackUrl(PUB));
        assertFalse(PackUrlGuard.isLanOrLoopbackUrl("https://[2606:4700:4700::1111]/pack.zip"));
        assertFalse(PackUrlGuard.isLanOrLoopbackUrl("https://[::ffff:8.8.8.8]/p.zip"));
    }

    @Test
    void publicUrlWinsForBothAudiences() {
        assertEquals(PUB, ResourcePackHost.deliveryUrl(PUB, LAN, false));
        assertEquals(PUB, ResourcePackHost.deliveryUrl(PUB, LAN, true));
        assertTrue(ResourcePackHost.packId(new byte[] {1, 2}).version() == 3);
    }

    @Test
    void packIdChangesWithContent() {
        assertTrue(
                !ResourcePackHost.packId(new byte[] {1}).equals(ResourcePackHost.packId(new byte[] {2})),
                "a new content hash must produce a new pack id so clients replace the old pack");
    }

    @Test
    void coordinatorLinkDegradesWhenFuguCoreIsMissing() {
        // No Bukkit server in the unit test environment: the link must be a safe no-op.
        assertFalse(PackCoordinatorLink.available());
        assertFalse(
                PackCoordinatorLink.register(
                        java.util.UUID.randomUUID(),
                        ResourcePackHost.PACK_KEY,
                        ResourcePackHost.PACK_LABEL,
                        ResourcePackHost.PACK_PURPOSE,
                        "",
                        LAN,
                        new byte[] {1},
                        false));
        PackCoordinatorLink.unregister(ResourcePackHost.PACK_KEY);
    }
}
