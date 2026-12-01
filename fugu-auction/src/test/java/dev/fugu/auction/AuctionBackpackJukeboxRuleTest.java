package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Regression test for BUG-070 (Auction rejects backpack jukebox items). */
final class AuctionBackpackJukeboxRuleTest {
    @Test
    void rejectsBackpackJukeboxAndAllowsNormalItems() {
        assertTrue(AuctionItemRules.rejectOffer(false, false, false, false, true));
        assertNotNull(AuctionItemRules.rejectReason(false, false, false, false, true));
        assertFalse(AuctionItemRules.rejectOffer(false, false, false, false, false));
        assertNull(AuctionItemRules.rejectReason(false, false, false, false, false));
    }
}
