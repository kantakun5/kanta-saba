package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void packKeyIsTheSharedCoordinatorKey() {
        assertEquals("gacha_tickets", GachaResourcePackService.PACK_KEY);
        assertEquals("ガチャ券", GachaResourcePackService.PACK_LABEL);
    }

    @Test
    void lanUrlNeverLeavesTheLan() {
        String lan = "http://192.168.11.10:8165/FuguGachaTickets.zip";
        assertEquals("", GachaResourcePackService.deliveryUrl("", lan, false));
        assertEquals(lan, GachaResourcePackService.deliveryUrl("", lan, true));
        assertEquals("", GachaResourcePackService.deliveryUrl(lan, lan, false));
    }

    @Test
    void publicUrlWinsWhenConfigured() {
        String lan = "http://192.168.11.10:8165/FuguGachaTickets.zip";
        String pub = "https://media.knt5.com/FuguGachaTickets.zip";
        assertEquals(pub, GachaResourcePackService.deliveryUrl(pub, lan, false));
        assertEquals(pub, GachaResourcePackService.deliveryUrl(pub, lan, true));
        assertFalse(GachaResourcePackService.deliveryUrl(pub, lan, false).contains("192.168"));
    }
}
