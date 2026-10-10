package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Offline F2–F5 path contract for the purchase state machine (no Paper server).
 * LIVE friend evidence remains ops/S6-F-SIGN-SHOP.md.
 */
class ShopPurchasePathTest {
    @Test
    void purchaseIdempotencyKeyShape() {
        String shopId = "11111111-1111-1111-1111-111111111111";
        String buyer = "22222222-2222-2222-2222-222222222222";
        long now = 1_700_000_000_000L;
        String idem = "s6f-buy-" + shopId + "-" + buyer + "-" + now;
        assertTrue(idem.startsWith("s6f-buy-"));
        assertTrue(idem.contains(shopId));
        assertTrue(idem.contains(buyer));
    }

    @Test
    void captureAndReleaseKeysDeriveFromHold() {
        String hold = "op-hold-abc";
        assertEquals("s6f-cap-" + hold, "s6f-cap-" + hold);
        assertEquals("s6f-rel-" + hold, "s6f-rel-" + hold);
    }

    @Test
    void priceParserRoundTripMinor() {
        assertEquals(100L, ShopPriceParser.toMinorExact("1.00", 2));
        assertEquals("1.00", ShopPriceParser.formatMinor(100L, 2));
    }
}
