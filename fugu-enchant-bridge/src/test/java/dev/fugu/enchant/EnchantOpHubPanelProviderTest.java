package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import org.junit.jupiter.api.Test;

class EnchantOpHubPanelProviderTest {
    @Test
    void buildViewShowsPresetsInputAndTwoStepConfirmation() {
        HubPanelView view =
                EnchantOpHubPanelProvider.buildView("diamond_sword sharpness 10", false);
        assertEquals("op_enchant", view.entryId());
        assertTrue(view.title().contains("OP専用"));
        assertEquals(6, view.sections().get(0).rows().size());
        assertEquals("preset_0", view.sections().get(0).rows().get(0).actionId());
        assertEquals(HubPanelView.TONE_OK, view.sections().get(0).rows().get(0).tone());
        assertEquals("preset_5", view.sections().get(0).rows().get(5).actionId());
        assertEquals(64, view.input().maxLength());
        assertEquals(EnchantOpHubPanelProvider.ACTION_REQ_GIVE, view.actions().get(0).id());

        HubPanelView confirm =
                EnchantOpHubPanelProvider.buildView("diamond_sword sharpness 10", true);
        assertEquals(2, confirm.actions().size());
        assertEquals(EnchantOpHubPanelProvider.ACTION_CONFIRM_GIVE, confirm.actions().get(0).id());
        assertEquals(EnchantOpHubPanelProvider.ACTION_CANCEL_OP, confirm.actions().get(1).id());
    }

    @Test
    void parseInputValidatesTokensAndLevelRange() {
        var p3 = EnchantOpHubPanelProvider.parseInput("diamond_sword sharpness 10");
        assertNotNull(p3);
        assertEquals("diamond_sword", p3.materialToken());
        assertEquals("sharpness", p3.enchantToken());
        assertEquals(10, p3.level());
        assertEquals("", p3.playerToken());

        var p4 = EnchantOpHubPanelProvider.parseInput("bow power 255 Steve");
        assertNotNull(p4);
        assertEquals(255, p4.level());
        assertEquals("Steve", p4.playerToken());

        assertNull(EnchantOpHubPanelProvider.parseInput("diamond_sword sharpness"));
        assertNull(EnchantOpHubPanelProvider.parseInput("diamond_sword sharpness 0"));
        assertNull(EnchantOpHubPanelProvider.parseInput("diamond_sword sharpness abc"));

        HubPanelView denied = EnchantOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.enchant.admin", denied.sections().get(0).rows().get(0).value());
    }
}
