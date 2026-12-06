package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RaidHubPanelProviderTest {
    @Test
    void rendersActiveRaidStatusAndParticipantState() {
        RaidHubPanelProvider.RaidSnapshot active =
                new RaidHubPanelProvider.RaidSnapshot(
                        true,
                        RaidRunState.ACTIVE,
                        3,
                        125L,
                        18,
                        24,
                        true,
                        12,
                        "R7-1a2b",
                        true);
        RaidHubPanelProvider provider =
                new RaidHubPanelProvider(id -> active, id -> RaidHubPanelProvider.Access.ALLOWED);
        assertEquals(Set.of("raid_status"), provider.supportedEntryIds());

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Hanako", "raid_status")).join();
        assertEquals("raid_status", view.entryId());
        assertEquals("参加中", view.statusBadge());
        assertEquals(HubPanelView.TONE_OK, view.statusTone());
        assertEquals(4, view.metrics().size());
        assertEquals("レイド状態", view.metrics().get(0).label());
        assertEquals("進行中", view.metrics().get(0).value());
        assertEquals("参加者数", view.metrics().get(1).label());
        assertEquals("3人", view.metrics().get(1).value());
        assertEquals("残り時間", view.metrics().get(2).label());
        assertEquals("2:05", view.metrics().get(2).value());
        assertEquals("残存Mob", view.metrics().get(3).label());
        assertEquals("18 / 24", view.metrics().get(3).value());

        assertEquals(1, view.sections().size());
        var rows = view.sections().get(0).rows();
        assertTrue(rows.stream().anyMatch(r -> r.label().equals("レイアウト準備") && r.value().equals("準備完了")));
        assertTrue(rows.stream().anyMatch(r -> r.label().equals("進行中ランID") && r.value().equals("R7-1a2b")));
        assertTrue(rows.stream().anyMatch(r -> r.label().equals("自身の参加状況") && r.value().equals("参加中")));
    }

    @Test
    void rendersIdleAndPermissionDeniedStates() {
        RaidHubPanelProvider.RaidSnapshot idle =
                new RaidHubPanelProvider.RaidSnapshot(
                        true, RaidRunState.IDLE, 0, 0L, 0, 0, false, 0, null, false);
        RaidHubPanelProvider idleProvider =
                new RaidHubPanelProvider(id -> idle, id -> RaidHubPanelProvider.Access.ALLOWED);
        HubPanelView idleView =
                idleProvider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Ken", "raid_status")).join();
        assertEquals("待機中", idleView.metrics().get(0).value());
        assertEquals("-", idleView.metrics().get(2).value());
        assertTrue(idleView.sections().get(0).rows().stream().anyMatch(r -> r.label().equals("自身の参加状況") && r.value().equals("未参加")));

        RaidHubPanelProvider deniedProvider =
                new RaidHubPanelProvider(id -> idle, id -> RaidHubPanelProvider.Access.DENIED);
        HubPanelView deniedView =
                deniedProvider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Ken", "raid_status")).join();
        assertEquals("権限なし", deniedView.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, deniedView.statusTone());
    }
}
