package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Coordinator hand-off for the BetterModel hunt pack (B-134). */
final class HuntModelPackTest {
    private static final String LAN = "http://192.168.11.10:8166/nikillum.zip";
    private static final String PUB = "https://media.knt5.com/nikillum.zip";

    @Test
    void coordinatorKeyAndJapaneseLabelsAreStable() {
        assertEquals("hunt_models", HuntModelPack.PACK_KEY);
        assertEquals("ハントボス見た目", HuntModelPack.PACK_LABEL);
        assertEquals("BetterModel のハントボスモデル", HuntModelPack.PACK_PURPOSE);
    }

    @Test
    void outsidePlayerNeverSeesTheLanUrl() {
        assertEquals("", HuntModelPack.deliveryUrl("", LAN, false));
        assertEquals(LAN, HuntModelPack.deliveryUrl("", LAN, true));
        assertEquals("", HuntModelPack.deliveryUrl(LAN, LAN, false));
        assertTrue(HuntModelPack.deliveryUrl(LAN, LAN, false).isEmpty());
    }

    @Test
    void publicUrlWinsForBothAudiences() {
        assertEquals(PUB, HuntModelPack.deliveryUrl(PUB, LAN, false));
        assertEquals(PUB, HuntModelPack.deliveryUrl(PUB, LAN, true));
    }

    @Test
    void packIdStaysStableForUpdates() {
        // The hunt pack keeps one id so a rebuilt zip replaces the previous pack in place.
        assertTrue(HuntModelPack.PACK_ID.version() == 3);
        assertEquals(
                HuntModelPack.PACK_ID,
                java.util.UUID.nameUUIDFromBytes("fugu-hunt-boss-pack-v2".getBytes()));
    }
}
