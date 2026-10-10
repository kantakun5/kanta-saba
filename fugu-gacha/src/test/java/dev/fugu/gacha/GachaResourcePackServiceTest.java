package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
