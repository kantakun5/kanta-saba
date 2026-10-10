package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.protocol.StateS2C;
import org.junit.jupiter.api.Test;

class HudRendererModelTest {
    @Test
    void formatsExactBalanceAndHidesWhenStaleOrMetadataMismatch() {
        HudRendererModel model = new HudRendererModel("fugu_coin", 1, 1, 2, 2_000L);
        assertTrue(model.isHidden());

        model.onState(new StateS2C(1L, 20.0d, 10.0d, "fugu_coin", 12345L, 1, 1), 1_000L);
        assertFalse(model.isHidden());
        assertTrue(model.isPerformanceVisible());
        assertEquals("20.0 TPS / 10.0 ms", model.performanceText());
        assertEquals("123.45", model.balanceText());

        model.onState(new StateS2C(2L, 19.0d, 12.0d, "fugu_coin", 100L, 2, 1), 1_500L);
        assertTrue(model.isHidden());
        assertEquals("123.45", model.balanceText());

        model.onState(new StateS2C(3L, -1.0d, -1.0d, "fugu_coin", 50L, 1, 1), 2_000L);
        assertFalse(model.isHidden());
        assertFalse(model.isPerformanceVisible());
        assertEquals("0.50", model.balanceText());

        model.tick(5_000L);
        assertTrue(model.isHidden());
        assertEquals("--", model.performanceText());
        assertEquals("0.50", model.balanceText());
    }

    @Test
    void sequenceRewindAfterServerRestartStillUpdatesBalance() {
        HudRendererModel model = new HudRendererModel("fugu_coin", 1, 1, 2, 5_000L);
        model.onState(new StateS2C(50_000L, -1.0d, -1.0d, "fugu_coin", 10_000L, 1, 1), 1_000L);
        assertEquals("100.00", model.balanceText());

        assertTrue(model.onState(new StateS2C(1L, -1.0d, -1.0d, "fugu_coin", 12_500L, 1, 1), 1_100L));
        assertEquals("125.00", model.balanceText());
        assertEquals(1L, model.lastSequence().orElseThrow());
    }

    @Test
    void nearbyOlderSequenceDoesNotRollBalanceBack() {
        HudRendererModel model = new HudRendererModel("fugu_coin", 1, 1, 2, 5_000L);
        model.onState(new StateS2C(10L, -1.0d, -1.0d, "fugu_coin", 200L, 1, 1), 1_000L);
        assertFalse(model.onState(new StateS2C(9L, -1.0d, -1.0d, "fugu_coin", 100L, 1, 1), 1_010L));
        assertEquals("2.00", model.balanceText());
        assertEquals(10L, model.lastSequence().orElseThrow());
    }

    @Test
    void noticeRefreshKeepsYenWhenStateIsMissing() {
        HudRendererModel model = new HudRendererModel("fugu_coin", 1, 1, 2, 5_000L);
        assertTrue(model.isHidden());
        model.refreshBalance(1_234_56L, 1_000L);
        assertFalse(model.isHidden());
        assertEquals("1234.56", model.balanceText());
        assertEquals(1_234_56L, model.balanceMinor().orElseThrow());
        assertTrue(model.lastSequence().isEmpty());
    }
}
