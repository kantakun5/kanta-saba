package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MarketSettingsTest {
    @Test
    void safeSignalCapBpsClampsStaleConfigBelowNoiseWhilePreservingZeroNoise() {
        int clamped = MarketSettings.safeSignalCapBps(40, 40, MarketRules.DEFAULT_SIGNAL_CAP_BPS);
        assertEquals(MarketRules.DEFAULT_SIGNAL_CAP_BPS, clamped);
        assertTrue(clamped < 40);

        assertEquals(MarketRules.DEFAULT_SIGNAL_CAP_BPS, MarketSettings.safeSignalCapBps(100, 40, 15));
        assertEquals(9, MarketSettings.safeSignalCapBps(40, 10, 15));
        assertEquals(0, MarketSettings.safeSignalCapBps(40, 1, 15));
        assertEquals(12, MarketSettings.safeSignalCapBps(12, 40, 15));
        assertEquals(15, MarketSettings.safeSignalCapBps(9_999, 40, 15));
        assertEquals(15, MarketSettings.safeSignalCapBps(-1, 40, 15));

        // Synthetic market / sales smoke overlay runs with noise-bps=0; preserve explicit signal cap.
        assertEquals(40, MarketSettings.safeSignalCapBps(40, 0, 15));
    }
}
