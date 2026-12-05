package dev.fugu.companion.client.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MarketClientStateTest {
    @Test
    void toastQueueDeduplicatesCapsAtThreeAndExpiresCleanly() {
        MarketClientState state = new MarketClientState();
        long t0 = 1_000_000L;
        MarketToast a = new MarketToast(1L, "MOVE", "急変動", "FUGU", "COD", "HIGH", "A", "d", 500, t0);
        MarketToast b = new MarketToast(2L, "FX", "為替公表", "USDJPY", "GOLD_INGOT", "INFO", "B", "d", 0, t0);
        MarketToast c = new MarketToast(3L, "DIVIDEND", "配当", "", "GOLD_NUGGET", "INFO", "C", "d", 0, t0);
        MarketToast d = new MarketToast(4L, "BULLETIN", "速報", "", "PAPER", "INFO", "D", "d", 0, t0);

        state.pushToast(a, t0);
        state.pushToast(a, t0 + 10L); // duplicate id ignored
        assertEquals(1, state.activeToastCount(t0 + 20L));

        state.pushToast(b, t0 + 100L);
        state.pushToast(c, t0 + 200L);
        state.pushToast(d, t0 + 300L);
        List<MarketClientState.ActiveToast> active = state.activeToasts(t0 + 400L);
        assertEquals(3, active.size());
        assertEquals(4L, active.get(0).toast().id()); // newest on top
        assertEquals(2L, active.get(2).toast().id()); // oldest (id=1) evicted

        // Fade out near expiry
        List<MarketClientState.ActiveToast> fading =
                state.activeToasts(t0 + 300L + MarketClientState.TOAST_DURATION_MS - 100L);
        assertEquals(1, fading.size());
        assertTrue(fading.get(0).alpha() > 0.0f && fading.get(0).alpha() < 1.0f);

        // Expired completely
        long afterExpiry = t0 + 300L + MarketClientState.TOAST_DURATION_MS + 10L;
        assertTrue(state.activeToasts(afterExpiry).isEmpty());

        // Re-sending previously seen id is still ignored by LRU cache
        state.pushToast(d, afterExpiry + 100L);
        assertEquals(0, state.activeToastCount(afterExpiry + 100L));
    }

    @Test
    void clearResetsSnapshotAndToasts() {
        MarketClientState state = new MarketClientState();
        byte[] snapBytes = MarketProtocolCodec.encodeSnapshotS2C(MarketSnapshot.EMPTY);
        state.onSnapshotBytes(snapBytes);
        state.pushToast(
                new MarketToast(5L, "BULLETIN", "速報", "", "PAPER", "INFO", "Test", "", 0, 100L),
                100L);
        assertTrue(state.hasSnapshot());
        assertEquals(1, state.activeToastCount(200L));

        state.clear();
        assertFalse(state.hasSnapshot());
        assertEquals(0, state.activeToastCount(200L));
    }
}
