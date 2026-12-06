package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import org.junit.jupiter.api.Test;

class PotionsOpHubPanelProviderTest {
    @Test
    void buildViewListsAll13PotionsAndTwoStepGiveClear() {
        HubPanelView view =
                PotionsOpHubPanelProvider.buildView(PotionKind.SHRINK, null, "Steve 3");
        assertEquals("op_potions", view.entryId());
        assertTrue(view.title().contains("OP専用"));
        assertEquals("13種", view.metrics().get(0).value());
        assertEquals(13, view.sections().get(0).rows().size());
        assertEquals("select_pot_0", view.sections().get(0).rows().get(0).actionId());
        assertEquals("select_pot_12", view.sections().get(0).rows().get(12).actionId());
        assertEquals(HubPanelView.TONE_OK, view.sections().get(0).rows().get(3).tone());
        assertEquals("Steve 3", view.input().value());
        assertEquals(2, view.actions().size());
        assertEquals(PotionsOpHubPanelProvider.ACTION_REQ_GIVE, view.actions().get(0).id());
        assertEquals(PotionsOpHubPanelProvider.ACTION_REQ_CLEAR, view.actions().get(1).id());

        HubPanelView confirm =
                PotionsOpHubPanelProvider.buildView(
                        PotionKind.SHRINK,
                        new PotionsOpHubPanelProvider.PendingConfirm(
                                PotionsOpHubPanelProvider.PendingOp.GIVE,
                                PotionKind.SHRINK,
                                java.util.UUID.randomUUID(),
                                "Steve",
                                3),
                        "Steve 3");
        assertEquals(PotionsOpHubPanelProvider.ACTION_CONFIRM_GIVE, confirm.actions().get(0).id());
        assertEquals(PotionsOpHubPanelProvider.ACTION_CANCEL_OP, confirm.actions().get(1).id());
    }

    @Test
    void parseGiveInputAndDeniedView() {
        var empty = PotionsOpHubPanelProvider.parseGiveInput("");
        assertEquals("", empty.playerName());
        assertEquals(1, empty.count());

        var countOnly = PotionsOpHubPanelProvider.parseGiveInput("5");
        assertEquals("", countOnly.playerName());
        assertEquals(5, countOnly.count());

        var playerOnly = PotionsOpHubPanelProvider.parseGiveInput("Alex");
        assertEquals("Alex", playerOnly.playerName());
        assertEquals(1, playerOnly.count());

        var both = PotionsOpHubPanelProvider.parseGiveInput("Alex 12");
        assertEquals("Alex", both.playerName());
        assertEquals(12, both.count());

        assertNull(PotionsOpHubPanelProvider.parseGiveInput("Alex 0"));
        assertNull(PotionsOpHubPanelProvider.parseGiveInput("a b c"));

        HubPanelView denied = PotionsOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.potions.admin", denied.sections().get(0).rows().get(0).value());
    }
}
