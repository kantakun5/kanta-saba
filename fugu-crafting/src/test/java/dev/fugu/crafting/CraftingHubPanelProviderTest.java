package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class CraftingHubPanelProviderTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final class StubRuntime implements CraftingHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwScheduler;
        boolean online = true;
        int count = 42;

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
                throw new IllegalStateException("scheduler down");
            }
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public int craftCount(UUID playerId) {
            return count;
        }
    }

    @Test
    void statusAndGuideTabsShowFullDetailsAndValidActionIds() {
        StubRuntime rt = new StubRuntime();
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        assertEquals(Set.of("craftlevel"), provider.supportedEntryIds());

        UUID pid = UUID.randomUUID();
        HubPanelView status =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("Lv.2", status.statusBadge());
        assertEquals(4, status.metrics().size());
        assertEquals("42 個", status.metrics().get(1).value());
        assertEquals("あと 18 個", status.metrics().get(2).value());
        assertFalse(status.actions().get(0).enabled()); // already on tab_status
        assertTrue(status.actions().get(1).enabled());
        assertSafeIds(status);

        HubPanelView guide =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_guide", "")).join();
        assertTrue(guide.actions().get(0).enabled());
        assertFalse(guide.actions().get(1).enabled()); // already on tab_guide
        assertSafeIds(guide);
        assertEquals(3, guide.sections().size());
        assertTrue(guide.sections().get(0).rows().stream().anyMatch(r -> r.subtext().contains("金床")));
        assertEquals(6, guide.sections().get(1).rows().size());
        assertEquals(5, guide.sections().get(2).rows().size());

        // Switch back to status
        HubPanelView back =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_status", "")).join();
        assertFalse(back.actions().get(0).enabled());
        assertTrue(back.actions().get(1).enabled());

        // Scheduler error fails safe
        rt.primaryThread = false;
        rt.throwScheduler = true;
        HubPanelView stopped =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("停止中", stopped.statusBadge());
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches(), "invalid action id: " + action.id());
        }
    }
}
