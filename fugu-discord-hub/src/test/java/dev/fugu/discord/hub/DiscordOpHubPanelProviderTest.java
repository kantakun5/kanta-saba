package dev.fugu.discord.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import dev.fugu.discord.hub.presence.PresenceBridge;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiscordOpHubPanelProviderTest {
    @Test
    void buildViewSupportsTabsInputAndTwoStepConfirmation() {
        PresenceBridge.Entry presenceEntry =
                new PresenceBridge.Entry(
                        UUID.randomUUID(),
                        "123456789012345678",
                        PresenceBridge.DiscordPresence.ONLINE,
                        System.currentTimeMillis());
        DiscordOpHubPanelProvider.StatusSnapshot snap =
                new DiscordOpHubPanelProvider.StatusSnapshot(
                        true,
                        true,
                        "DiscordSrvLinkSource",
                        42L,
                        1,
                        true,
                        true,
                        12,
                        60,
                        10,
                        List.of(presenceEntry),
                        List.of("[MC→DC] Alice: hello"));

        HubPanelView statusView =
                DiscordOpHubPanelProvider.buildView(
                        snap,
                        DiscordOpHubPanelProvider.Tab.STATUS,
                        null,
                        "Steve",
                        List.of("対象: mc:abc", "personId: p1"));
        assertEquals("op_discord", statusView.entryId());
        assertTrue(statusView.title().contains("OP専用"));
        assertEquals("稼働中", statusView.metrics().get(0).value());
        assertEquals("42", statusView.metrics().get(1).value());
        assertEquals("1名", statusView.metrics().get(2).value());
        assertEquals("設定済み", statusView.metrics().get(3).value());
        assertEquals("照会対象名 または しきい値(分)", statusView.input().placeholder());
        assertEquals(2, statusView.sections().size());
        assertEquals(6, statusView.actions().size());

        HubPanelView presenceView =
                DiscordOpHubPanelProvider.buildView(
                        snap, DiscordOpHubPanelProvider.Tab.PRESENCE, null, "", List.of());
        assertEquals("ONLINE", presenceView.sections().get(0).rows().get(0).value());

        HubPanelView catchupView =
                DiscordOpHubPanelProvider.buildView(
                        snap,
                        DiscordOpHubPanelProvider.Tab.CATCHUP,
                        new DiscordOpHubPanelProvider.PendingConfirm(
                                DiscordOpHubPanelProvider.PendingOp.THRESHOLD, 30),
                        "30",
                        List.of());
        assertEquals("[MC→DC] Alice: hello", catchupView.sections().get(0).rows().get(0).value());
        assertEquals(2, catchupView.actions().size());
        assertEquals(DiscordOpHubPanelProvider.ACTION_CONFIRM_THRESHOLD, catchupView.actions().get(0).id());
        assertEquals(DiscordOpHubPanelProvider.ACTION_CANCEL_OP, catchupView.actions().get(1).id());
    }

    @Test
    void thresholdParserAndPermissionDeniedViewWorkCorrectly() {
        assertEquals(30, DiscordOpHubPanelProvider.parseThresholdMinutes("30"));
        assertEquals(0, DiscordOpHubPanelProvider.parseThresholdMinutes("0"));
        assertNull(DiscordOpHubPanelProvider.parseThresholdMinutes("-1"));
        assertNull(DiscordOpHubPanelProvider.parseThresholdMinutes("abc"));

        HubPanelView denied = DiscordOpHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.discord.admin", denied.sections().get(0).rows().get(0).value());
    }
}
