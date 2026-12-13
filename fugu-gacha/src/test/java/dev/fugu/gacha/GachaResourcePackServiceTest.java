package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.pack.UnifiedResourcePackService;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

final class GachaResourcePackServiceTest {
    @Test
    void joinUrlTrimsTrailingSlash() {
        assertEquals(
                "http://192.168.11.10:8165/FuguGachaTickets.zip",
                GachaResourcePackService.joinUrl("http://192.168.11.10:8165/", "/FuguGachaTickets.zip"));
    }

    @Test
    void normalizeHttpPathAddsLeadingSlash() {
        assertEquals("/FuguGachaTickets.zip", GachaResourcePackService.normalizeHttpPath("FuguGachaTickets.zip"));
    }

    @Test
    void sha1HexIsStable() {
        byte[] hash = GachaResourcePackService.sha1("test".getBytes());
        assertEquals(40, GachaResourcePackService.toHex(hash).length());
        assertTrue(GachaResourcePackService.toHex(hash).matches("[0-9a-f]+"));
    }

    @Test
    void delegatesToUnifiedAndClearsOnStop() {
        UnifiedResourcePackService stub = new UnifiedResourcePackService() {
            @Override
            public boolean isActive() {
                return true;
            }

            @Override
            public boolean sendToPlayer(UUID playerId) {
                return true;
            }

            @Override
            public String downloadUrl() {
                return "https://example.com/packs/FuguUnifiedPack.zip";
            }

            @Override
            public String sha1Hex() {
                return "0123456789abcdef0123456789abcdef01234567";
            }

            @Override
            public int boundPort() {
                return 8165;
            }
        };

        GachaResourcePackService svc = new GachaResourcePackService(null, Logger.getLogger("test"), () -> stub);
        svc.start();
        assertTrue(svc.enabled());
        assertEquals("https://example.com/packs/FuguUnifiedPack.zip", svc.downloadUrl());
        assertEquals("0123456789abcdef0123456789abcdef01234567", svc.sha1Hex());
        assertEquals(8165, svc.boundPort());

        svc.stop();
        assertFalse(svc.enabled());
        assertEquals(0, svc.boundPort());
    }
}
