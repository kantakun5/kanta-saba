package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SlotOddsHubPanelProviderTest {
    @Test
    void defaultsTo100AndSwitchesStakeOnAction() {
        SlotOddsHubPanelProvider provider =
                new SlotOddsHubPanelProvider(
                        id -> SlotOddsHubPanelProvider.Access.ALLOWED, () -> SlotLuck.NONE);
        assertEquals(Set.of("slot_odds"), provider.supportedEntryIds());

        UUID playerId = UUID.randomUUID();
        HubPanelView initial =
                provider.inspect(HubPanelRequest.inspect(playerId, "Alice", "slot_odds")).join();
        assertEquals("100F", initial.metrics().get(0).value());
        assertEquals("98.00%", initial.metrics().get(1).value());
        assertEquals("通常 (本番)", initial.metrics().get(2).value());
        assertEquals("×50 / 7役", initial.metrics().get(3).value());
        assertEquals(5, initial.actions().size());
        assertEquals(HubPanelView.STYLE_PRIMARY, initial.actions().get(2).style()); // stake_100
        assertEquals(HubPanelView.STYLE_SECONDARY, initial.actions().get(4).style()); // stake_10000

        String initialApple =
                initial.sections().get(0).rows().stream()
                        .filter(r -> r.label().equals("リンゴ×3"))
                        .findFirst()
                        .orElseThrow()
                        .value();

        HubPanelView switched =
                provider.act(HubPanelRequest.action(playerId, "Alice", "slot_odds", "stake_10000"))
                        .join();
        assertEquals("10000F", switched.metrics().get(0).value());
        assertEquals(HubPanelView.STYLE_SECONDARY, switched.actions().get(2).style());
        assertEquals(HubPanelView.STYLE_PRIMARY, switched.actions().get(4).style());
        assertEquals("ベット額を 10000F に切り替えました", switched.notice());
        assertEquals(HubPanelView.TONE_OK, switched.noticeTone());

        String switchedApple =
                switched.sections().get(0).rows().stream()
                        .filter(r -> r.label().equals("リンゴ×3"))
                        .findFirst()
                        .orElseThrow()
                        .value();
        assertNotEquals(initialApple, switchedApple);

        provider.clearPlayer(playerId);
        assertEquals(100L, provider.selectedStakeMajor(playerId));
    }

    @Test
    void rejectsUnauthorizedPlayer() {
        SlotOddsHubPanelProvider provider =
                new SlotOddsHubPanelProvider(
                        id -> SlotOddsHubPanelProvider.Access.DENIED, () -> SlotLuck.NONE);
        HubPanelView view =
                provider.act(HubPanelRequest.action(UUID.randomUUID(), "Bob", "slot_odds", "stake_1"))
                        .join();
        assertEquals("権限なし", view.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, view.statusTone());
        assertTrue(view.actions().isEmpty());
    }
}
