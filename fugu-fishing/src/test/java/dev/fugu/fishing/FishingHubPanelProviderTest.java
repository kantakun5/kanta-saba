package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class FishingHubPanelProviderTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final class StubRuntime implements FishingHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwScheduler = false;
        boolean online = true;
        String world = "world";
        int discovered = 14;
        long dailySold = 7_500L;
        int invFishCount = 3;
        int displayCount = 2;
        boolean tourneyActive = false;
        int openUiCalls = 0;
        int openClassicCalls = 0;
        int sellAllCalls = 0;
        int voteCalls = 0;

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            if (throwScheduler) {
                throw new IllegalStateException("scheduler stopped");
            }
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public String worldName(UUID playerId) {
            return world;
        }

        @Override
        public FishingHubPanelProvider.SummarySnapshot readSummary(UUID playerId) {
            FishingTournamentService.TourneyStatus ts =
                    new FishingTournamentService.TourneyStatus(
                            tourneyActive,
                            tourneyActive ? "BIGGEST_SIZE" : "",
                            tourneyActive ? "最大サイズ部門" : "開催待機中",
                            "",
                            "",
                            tourneyActive ? 300 : 0,
                            1200,
                            1,
                            2,
                            List.of(),
                            0.0,
                            0);
            return new FishingHubPanelProvider.SummarySnapshot(
                    discovered, 35, 88, dailySold, 25_000L, invFishCount, displayCount, 6, true, "", ts);
        }

        @Override
        public boolean openFishingUi(UUID playerId) {
            openUiCalls++;
            return true;
        }

        @Override
        public boolean openClassicGui(UUID playerId) {
            openClassicCalls++;
            return true;
        }

        @Override
        public FishingGameplayService.OpResult sellAll(UUID playerId) {
            sellAllCalls++;
            invFishCount = 0;
            dailySold += 1_200L;
            return FishingGameplayService.OpResult.ok("3匹の魚を合計 1,200 コインで売却しました");
        }

        @Override
        public FishingTournamentService.VoteOutcome voteTourney(UUID playerId) {
            voteCalls++;
            tourneyActive = true;
            return new FishingTournamentService.VoteOutcome(true, true, "投票成立！釣り大会を開始しました", 2, 2);
        }
    }

    @Test
    void inspectAndAllActionsRenderLiveMetricsAndSafetyChecks() {
        StubRuntime rt = new StubRuntime();
        FishingHubPanelProvider provider = new FishingHubPanelProvider(rt);
        assertEquals(Set.of("fishing"), provider.supportedEntryIds());

        UUID pid = UUID.randomUUID();
        HubPanelView view = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "fishing")).join();
        assertEquals("fishing", view.entryId());
        assertEquals(4, view.metrics().size());
        assertEquals("14/35", view.metrics().get(0).value());
        assertEquals("7,500/25,000", view.metrics().get(1).value());
        assertTrue(view.metrics().get(2).value().contains("待機中"));
        assertEquals("2/6", view.metrics().get(3).value());
        assertSafeActionIds(view);

        HubPanelView sold = provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "sell_all")).join();
        assertEquals(1, rt.sellAllCalls);
        assertEquals(HubPanelView.TONE_OK, sold.noticeTone());
        assertTrue(sold.refreshDashboard());
        assertEquals("8,700/25,000", sold.metrics().get(1).value());

        HubPanelView voted = provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "vote_tourney")).join();
        assertEquals(1, rt.voteCalls);
        assertTrue(voted.metrics().get(2).value().contains("開催中"));
        assertFalse(voted.actions().get(2).enabled()); // vote button disabled once active

        provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "open_gui")).join();
        provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "open_classic")).join();
        assertEquals(1, rt.openUiCalls);
        assertEquals(1, rt.openClassicCalls);

        rt.online = false;
        assertEquals("オフライン", provider.inspect(HubPanelRequest.inspect(pid, "Taro", "fishing")).join().statusBadge());

        rt.online = true;
        rt.world = "fugu_raid_t2";
        int uiBefore = rt.openUiCalls;
        int classicBefore = rt.openClassicCalls;
        int sellBefore = rt.sellAllCalls;
        assertEquals(HubPanelView.TONE_WARN, provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "open_gui")).join().noticeTone());
        assertEquals(HubPanelView.TONE_WARN, provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "open_classic")).join().noticeTone());
        assertEquals(HubPanelView.TONE_WARN, provider.act(HubPanelRequest.action(pid, "Taro", "fishing", "sell_all")).join().noticeTone());
        assertEquals(uiBefore, rt.openUiCalls);
        assertEquals(classicBefore, rt.openClassicCalls);
        assertEquals(sellBefore, rt.sellAllCalls);

        rt.world = "world";
        rt.primaryThread = false;
        rt.throwScheduler = true;
        assertEquals("停止中", provider.inspect(HubPanelRequest.inspect(pid, "Taro", "fishing")).join().statusBadge());
    }

    private static void assertSafeActionIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches(), "Unsafe action id: " + action.id());
        }
    }
}
