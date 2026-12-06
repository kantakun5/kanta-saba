package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import org.junit.jupiter.api.Test;

class MinionHubPanelProviderTest {
    private static final MinionPriceMath.ShopRates RATES =
            MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2_000);

    @Test
    void nonAdminGetsOnlyToggleActionsAndMatchesState() {
        HubPanelView offView = MinionHubPanelProvider.buildView(false, 25_000L, 5_000L, 10, RATES, false);
        assertEquals("minionsell", offView.entryId());
        assertEquals(4, offView.metrics().size());
        assertEquals("OFF", offView.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_WARN, offView.metrics().get(0).tone());
        assertEquals("250.00 ふぐコイン", offView.metrics().get(1).value());
        assertEquals("5000.00 ふぐコイン", offView.metrics().get(2).value());
        assertEquals("80%", offView.metrics().get(3).value());

        assertEquals(2, offView.actions().size());
        assertEquals("toggle_on", offView.actions().get(0).id());
        assertTrue(offView.actions().get(0).enabled());
        assertEquals("toggle_off", offView.actions().get(1).id());
        assertFalse(offView.actions().get(1).enabled());

        HubPanelView onView = MinionHubPanelProvider.buildView(true, 500_000L, 5_000L, 10, RATES, false);
        assertEquals("ON", onView.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_OK, onView.metrics().get(0).tone());
        assertFalse(onView.actions().get(0).enabled());
        assertTrue(onView.actions().get(1).enabled());
        assertEquals(HubPanelView.TONE_WARN, onView.sections().get(0).rows().get(1).tone());
    }

    @Test
    void adminGetsRunNowActionAndUncappedMissingRatesHandled() {
        HubPanelView adminView = MinionHubPanelProvider.buildView(true, 0L, 0L, 15, null, true);
        assertEquals(3, adminView.actions().size());
        assertEquals("run_now", adminView.actions().get(2).id());
        assertEquals(HubPanelView.STYLE_DANGER, adminView.actions().get(2).style());
        assertTrue(adminView.actions().get(2).enabled());
        assertEquals("無制限", adminView.metrics().get(2).value());
        assertEquals("未読込", adminView.metrics().get(3).value());
        assertEquals(HubPanelView.TONE_WARN, adminView.metrics().get(3).tone());
        assertFalse(MinionHubPanelProvider.canRunNow(false));
        assertTrue(MinionHubPanelProvider.canRunNow(true));

        HubPanelView confirmView =
                MinionHubPanelProvider.buildView(true, 0L, 0L, 15, null, true, true);
        assertEquals(4, confirmView.actions().size());
        assertEquals(MinionHubPanelProvider.ACTION_CONFIRM_RUN, confirmView.actions().get(2).id());
        assertEquals(HubPanelView.STYLE_DANGER, confirmView.actions().get(2).style());
        assertEquals(MinionHubPanelProvider.ACTION_CANCEL_RUN, confirmView.actions().get(3).id());

        HubPanelView denied = MinionHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.minion.sell", denied.sections().get(0).rows().get(0).value());
    }
}
