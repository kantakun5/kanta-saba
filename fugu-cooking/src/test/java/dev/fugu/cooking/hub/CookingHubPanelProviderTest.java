package dev.fugu.cooking.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class CookingHubPanelProviderTest {

    private static CookingHubPanelProvider.Runtime fakeRuntime(
            CookingHubPanelProvider.SummarySnapshot snapshot,
            AtomicBoolean studioOpened,
            AtomicBoolean guiOpened,
            AtomicBoolean classicOpened) {
        return new CookingHubPanelProvider.Runtime() {
            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public boolean isPrimaryThread() {
                return true;
            }

            @Override
            public void runOnMain(Runnable task) {
                task.run();
            }

            @Override
            public boolean isOnline(UUID playerId) {
                return true;
            }

            @Override
            public CookingHubPanelProvider.SummarySnapshot readSummary(UUID playerId) {
                return snapshot;
            }

            @Override
            public boolean openGui(UUID playerId) {
                guiOpened.set(true);
                return true;
            }

            @Override
            public boolean openStudio(UUID playerId) {
                studioOpened.set(true);
                return true;
            }

            @Override
            public boolean openClassic(UUID playerId) {
                classicOpened.set(true);
                return true;
            }
        };
    }

    @Test
    void inspectShowsRankDexDailyAndJournalMetrics() {
        var snapshot = new CookingHubPanelProvider.SummarySnapshot(
                4, "街角の料理人", 17, 40, "親子丼", false, 3, 11, "");
        CookingHubPanelProvider provider = new CookingHubPanelProvider(
                fakeRuntime(snapshot, new AtomicBoolean(), new AtomicBoolean(), new AtomicBoolean()));
        assertEquals(Set.of("cooking"), provider.supportedEntryIds());

        HubPanelView view = provider.inspect(
                HubPanelRequest.inspect(UUID.randomUUID(), "Chef", "cooking")).join();
        assertEquals("cooking", view.entryId());
        assertEquals(4, view.metrics().size());
        assertTrue(view.metrics().stream().anyMatch(m -> m.value().contains("17/40")), view.metrics().toString());
        assertTrue(view.metrics().stream().anyMatch(m -> m.value().contains("3/11")), view.metrics().toString());
        assertTrue(view.metrics().stream().anyMatch(m -> m.value().contains("Lv.4")), view.metrics().toString());
        assertTrue(view.metrics().stream().anyMatch(m -> m.value().contains("親子丼")), view.metrics().toString());
        assertTrue(view.actions().stream().anyMatch(a -> a.id().equals("open_gui")));
        assertTrue(view.actions().stream().anyMatch(a -> a.id().equals("open_studio")));
        assertTrue(view.actions().stream().anyMatch(a -> a.id().equals("open_classic")));
    }

    @Test
    void actOpenStudioAndClassicDispatch() {
        var snapshot = new CookingHubPanelProvider.SummarySnapshot(
                1, "見習いコック", 0, 40, "雑炊", false, 0, 11, "");
        AtomicBoolean studio = new AtomicBoolean();
        AtomicBoolean gui = new AtomicBoolean();
        AtomicBoolean classic = new AtomicBoolean();
        CookingHubPanelProvider provider = new CookingHubPanelProvider(
                fakeRuntime(snapshot, studio, gui, classic));
        UUID player = UUID.randomUUID();

        HubPanelView studioView = provider.act(
                HubPanelRequest.action(player, "Chef", "cooking", "open_studio")).join();
        assertTrue(studio.get());
        assertTrue(studioView.notice().contains("見た目スタジオ"), studioView.notice());

        provider.act(HubPanelRequest.action(player, "Chef", "cooking", "open_classic")).join();
        assertTrue(classic.get());

        provider.act(HubPanelRequest.action(player, "Chef", "cooking", "open_gui")).join();
        assertTrue(gui.get());
    }

    @Test
    void offlinePlayerGetsOfflineView() {
        CookingHubPanelProvider.Runtime runtime = new CookingHubPanelProvider.Runtime() {
            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public boolean isPrimaryThread() {
                return true;
            }

            @Override
            public void runOnMain(Runnable task) {
                task.run();
            }

            @Override
            public boolean isOnline(UUID playerId) {
                return false;
            }

            @Override
            public CookingHubPanelProvider.SummarySnapshot readSummary(UUID playerId) {
                throw new AssertionError("must not read summary while offline");
            }

            @Override
            public boolean openGui(UUID playerId) {
                return false;
            }

            @Override
            public boolean openStudio(UUID playerId) {
                return false;
            }

            @Override
            public boolean openClassic(UUID playerId) {
                return false;
            }
        };
        HubPanelView view = new CookingHubPanelProvider(runtime)
                .inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Chef", "cooking")).join();
        assertEquals("オフライン", view.statusBadge());
    }
}
