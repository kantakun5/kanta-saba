package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import org.junit.jupiter.api.Test;

class MobOpHubPanelProviderTest {
    @Test
    void buildViewLists10MobsNumberInputAndTwoStepSpawn() {
        HubPanelView view = MobOpHubPanelProvider.buildView(5, "4", false);
        assertEquals("op_rgbmob", view.entryId());
        assertTrue(view.title().contains("OP専用"));
        assertEquals(10, view.sections().get(0).rows().size());
        assertEquals("select_mob_0", view.sections().get(0).rows().get(0).actionId());
        assertEquals("select_mob_9", view.sections().get(0).rows().get(9).actionId());
        assertEquals(HubPanelView.TONE_OK, view.sections().get(0).rows().get(5).tone());
        assertEquals(HubPanelView.Input.MODE_NUMBER, view.input().mode());
        assertEquals(4, view.input().maxLength());
        assertEquals("4", view.input().value());
        assertEquals(MobOpHubPanelProvider.ACTION_REQ_SPAWN, view.actions().get(0).id());

        HubPanelView confirm = MobOpHubPanelProvider.buildView(5, "4", true);
        assertEquals(2, confirm.actions().size());
        assertEquals(MobOpHubPanelProvider.ACTION_CONFIRM_SPAWN, confirm.actions().get(0).id());
        assertEquals(MobOpHubPanelProvider.ACTION_CANCEL_OP, confirm.actions().get(1).id());
    }

    @Test
    void parseAmountAndDeniedView() {
        assertEquals(1, MobOpHubPanelProvider.parseAmount(""));
        assertEquals(1, MobOpHubPanelProvider.parseAmount("1"));
        assertEquals(16, MobOpHubPanelProvider.parseAmount("16"));
        assertNull(MobOpHubPanelProvider.parseAmount("0"));
        assertNull(MobOpHubPanelProvider.parseAmount("17"));
        assertNull(MobOpHubPanelProvider.parseAmount("abc"));

        HubPanelView denied = MobOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugumob.rgb.spawn", denied.sections().get(0).rows().get(0).value());
    }
}
