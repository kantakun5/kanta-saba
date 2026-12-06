package dev.fugu.holdings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class HoldingsOpHubPanelProviderTest {
    @Test
    void buildViewShowsMetricsAndTwoStepScanConfirmation() {
        HubPanelView initial =
                HoldingsOpHubPanelProvider.buildView(
                        1_700_000_000_000L, 12, 45, true, 72, false, ZoneId.of("Asia/Tokyo"));
        assertEquals("op_holdings", initial.entryId());
        assertTrue(initial.title().contains("OP専用"));
        assertEquals(4, initial.metrics().size());
        assertEquals("12件", initial.metrics().get(1).value());
        assertEquals("稼働中 (72品目)", initial.metrics().get(2).value());
        assertEquals(1, initial.actions().size());
        assertEquals(HoldingsOpHubPanelProvider.ACTION_REQ_SCAN, initial.actions().get(0).id());

        HubPanelView confirm =
                HoldingsOpHubPanelProvider.buildView(
                        0L, 0, 0, false, 0, true, ZoneId.of("Asia/Tokyo"));
        assertEquals("未実行", confirm.metrics().get(0).value());
        assertEquals("未接続", confirm.metrics().get(2).value());
        assertEquals(2, confirm.actions().size());
        assertEquals(HoldingsOpHubPanelProvider.ACTION_CONFIRM_SCAN, confirm.actions().get(0).id());
        assertEquals(HoldingsOpHubPanelProvider.ACTION_CANCEL_SCAN, confirm.actions().get(1).id());

        HubPanelView denied = HoldingsOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.holdings.admin", denied.sections().get(0).rows().get(0).value());
    }
}
