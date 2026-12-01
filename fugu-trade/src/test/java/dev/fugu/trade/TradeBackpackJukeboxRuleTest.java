package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Regression test for BUG-069 (Trade rejects backpack jukebox items). */
final class TradeBackpackJukeboxRuleTest {
    @Test
    void rejectsBackpackJukeboxAndAllowsNormalItems() {
        assertTrue(TradeItemRules.rejectOffer(false, false, false, false, true));
        assertNotNull(TradeItemRules.rejectReason(false, false, false, false, true));
        assertFalse(TradeItemRules.rejectOffer(false, false, false, false, false));
        assertNull(TradeItemRules.rejectReason(false, false, false, false, false));
    }
}
