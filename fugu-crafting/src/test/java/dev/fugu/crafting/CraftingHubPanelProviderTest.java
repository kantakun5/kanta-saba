package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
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
        boolean throwInHandler;
        boolean online = true;
        boolean guiAvailable = true;
        int count = 42;
        final List<UUID> guiOpens = new ArrayList<>();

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
            if (throwInHandler) {
                throw new IllegalStateException("boom");
            }
            return count;
        }

        @Override
        public boolean openCraftGui(UUID playerId) {
            if (!guiAvailable) {
                return false;
            }
            guiOpens.add(playerId);
            return true;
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
        assertEquals("作業台レベル・付け直し", status.title());
        assertEquals("Lv.2", status.statusBadge());
        assertEquals(4, status.metrics().size());
        assertEquals("42 個", status.metrics().get(1).value());
        assertEquals("あと 18 個", status.metrics().get(2).value());
        assertEquals(3, status.actions().size());
        assertFalse(status.actions().get(0).enabled()); // already on tab_status
        assertTrue(status.actions().get(1).enabled());
        assertEquals("現在レベルのレアリティ確率", status.sections().get(1).heading());
        assertSafeIds(status);

        HubPanelView guide =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_guide", "")).join();
        assertTrue(guide.actions().get(0).enabled());
        assertFalse(guide.actions().get(1).enabled()); // already on tab_guide
        assertSafeIds(guide);
        assertEquals(3, guide.sections().size());
        assertTrue(guide.sections().get(0).rows().stream().anyMatch(r -> r.subtext().contains("金床")));
        assertEquals("12種の付加効果", guide.sections().get(1).heading());
        assertEquals(12, guide.sections().get(1).rows().size());
        assertEquals(5, guide.sections().get(2).rows().size());

        HubPanelView back =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_status", "")).join();
        assertFalse(back.actions().get(0).enabled());
        assertTrue(back.actions().get(1).enabled());

        rt.primaryThread = false;
        rt.throwScheduler = true;
        HubPanelView stopped =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("停止中", stopped.statusBadge());
    }

    @Test
    void guideCoversAllTwelveAffixesWithTargetsAndDescriptions() {
        CraftTables tables = CraftTables.defaults();
        HubPanelView guide =
                CraftingHubPanelProvider.buildView(42, tables, CraftingHubPanelProvider.Tab.GUIDE);
        List<HubPanelView.Row> rows = guide.sections().get(1).rows();
        assertEquals(12, AffixKind.values().length);
        assertEquals(AffixKind.values().length, rows.size());
        for (int i = 0; i < AffixKind.values().length; i++) {
            AffixKind kind = AffixKind.values()[i];
            HubPanelView.Row row = rows.get(i);
            assertEquals(CraftTexts.affixName(kind), row.label());
            String expected = CraftTexts.affixTargets(kind) + "。" + CraftTexts.affixDescription(kind);
            assertEquals(expected, CraftingHubPanelProvider.affixGuideText(kind));
            assertTrue(row.subtext().startsWith(expected), "guide text for " + kind);
            assertTrue(row.subtext().contains("各レアリティ: "), "rarity summary for " + kind);
        }
    }

    @Test
    void openGuiActionOpensRerollTableWithNotice() {
        StubRuntime rt = new StubRuntime();
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        HubPanelView status =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        HubPanelView.Action open = status.actions().get(2);
        assertEquals(CraftingHubPanelProvider.ACT_OPEN_GUI, open.id());
        assertEquals("open_gui", open.id());
        assertEquals("付け直し台を開く", open.label());
        assertEquals(HubPanelView.STYLE_PRIMARY, open.style());
        assertTrue(open.enabled());
        assertTrue(rt.guiOpens.isEmpty(), "inspect must not open the GUI");

        rt.primaryThread = false;
        HubPanelView opened =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "open_gui", "")).join();
        assertEquals(List.of(pid), rt.guiOpens);
        assertEquals("付け直し台を開きました", opened.notice());
        assertEquals(HubPanelView.TONE_OK, opened.noticeTone());

        rt.guiAvailable = false;
        HubPanelView unavailable =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "open_gui", "")).join();
        assertEquals(1, rt.guiOpens.size());
        assertEquals(HubPanelView.TONE_WARN, unavailable.noticeTone());

        rt.online = false;
        rt.guiAvailable = true;
        HubPanelView offline =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "open_gui", "")).join();
        assertEquals("オフライン", offline.statusBadge());
        assertEquals(1, rt.guiOpens.size());
    }

    @Test
    void handlerExceptionCompletesFutureWithStoppedViewInsteadOfHanging() {
        StubRuntime rt = new StubRuntime();
        rt.throwInHandler = true;
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        rt.primaryThread = true;
        var mainFuture = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel"));
        assertTrue(mainFuture.isDone(), "primary-thread failure must complete future");
        HubPanelView mainView = mainFuture.join();
        assertEquals("停止中", mainView.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, mainView.statusTone());

        rt.primaryThread = false;
        var asyncFuture = provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_guide", ""));
        assertTrue(asyncFuture.isDone(), "scheduled-task failure must complete future");
        HubPanelView asyncView = asyncFuture.join();
        assertEquals("停止中", asyncView.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, asyncView.statusTone());
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches(), "invalid action id: " + action.id());
        }
    }
}
