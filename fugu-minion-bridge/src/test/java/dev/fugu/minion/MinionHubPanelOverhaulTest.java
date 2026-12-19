package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MinionHubPanelOverhaulTest {

    private static final MinionPriceMath.ShopRates RATES = MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2_000);
    private static final UUID PLAYER = UUID.fromString("66666666-6666-6666-6666-666666666666");

    static final class StubRuntime implements MinionHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean panelEnabled = true;
        boolean isAdmin;
        boolean autoSellOn = true;
        long sessionGeneration = 7L;
        boolean verified = true;
        OverhaulPanelData data = sampleData(2);
        final AtomicInteger dispatchCalls = new AtomicInteger();
        PanelTokens.TokenEntry lastDispatched;

        static OverhaulPanelData sampleData(int minions) {
            ArrayList<OverhaulPanelData.MinionSnap> snaps = new ArrayList<>();
            for (int i = 0; i < minions; i++) {
                snaps.add(
                        new OverhaulPanelData.MinionSnap(
                                "world," + i + ",64," + i,
                                100 + i,
                                42L + i,
                                3L,
                                "miner",
                                1,
                                2,
                                10_000L,
                                500L,
                                true,
                                100_000L,
                                "fugu_coin"));
            }
            return new OverhaulPanelData(true, true, true, null, snaps, true, 1, 0, 0, 0, 1);
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public MinionHubPanelProvider.AccessState checkAccess(UUID playerId) {
            return new MinionHubPanelProvider.AccessState(true, isAdmin);
        }

        @Override
        public String toggle(UUID playerId, boolean force) {
            autoSellOn = force;
            return MinionTexts.toggled(force);
        }

        @Override
        public String runNow() {
            return MinionTexts.started();
        }

        @Override
        public boolean isAutoSellEnabled(UUID playerId) {
            return autoSellOn;
        }

        @Override
        public long spentTodayMinor(UUID playerId) {
            return 0L;
        }

        @Override
        public long capCoins() {
            return 0L;
        }

        @Override
        public int intervalMinutes() {
            return 5;
        }

        @Override
        public MinionPriceMath.ShopRates rates() {
            return RATES;
        }

        @Override
        public boolean panelActionsEnabled() {
            return panelEnabled;
        }

        @Override
        public OverhaulPanelData overhaulData(UUID playerId) {
            return data;
        }

        @Override
        public long companionSessionGeneration(UUID playerId) {
            return sessionGeneration;
        }

        @Override
        public boolean companionVerified(UUID playerId) {
            return verified;
        }

        @Override
        public MinionHubPanelProvider.TokenDispatch dispatchToken(
                UUID playerId, PanelTokens.TokenEntry entry) {
            dispatchCalls.incrementAndGet();
            lastDispatched = entry;
            return MinionHubPanelProvider.TokenDispatch.accepted("dispatch-ok");
        }
    }

    private static List<String> tokenActions(HubPanelView view, String prefix) {
        ArrayList<String> out = new ArrayList<>();
        for (HubPanelView.Action action : view.actions()) {
            if (action.id().startsWith(prefix)) {
                out.add(action.id());
            }
        }
        return out;
    }

    private static HubPanelView inspect(MinionHubPanelProvider provider) throws Exception {
        return provider.inspect(HubPanelRequest.inspect(PLAYER, "Taro", "minionsell")).get(2, TimeUnit.SECONDS);
    }

    private static HubPanelView act(MinionHubPanelProvider provider, String actionId) throws Exception {
        return provider
                .act(HubPanelRequest.action(PLAYER, "Taro", "minionsell", actionId))
                .get(2, TimeUnit.SECONDS);
    }

    @Test
    void overhaulViewIssuesBoundTokensWithinLimits() throws Exception {
        StubRuntime rt = new StubRuntime();
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        HubPanelView view = inspect(provider);
        assertEquals(4, view.metrics().size());
        assertEquals("受取待ち", view.metrics().get(2).label());
        assertTrue(view.sections().size() <= 6);
        assertTrue(view.actions().size() <= 8);
        assertEquals(2, tokenActions(view, "sl_").size());
        assertEquals(1, tokenActions(view, "up_").size());
        assertEquals(1, tokenActions(view, "mt_").size());
        for (String id : tokenActions(view, "sl_")) {
            assertTrue(PanelTokens.isTokenActionId(id), id);
        }
        // Legacy setup rows still present.
        assertTrue(view.sections().stream().anyMatch(s -> s.heading().equals("設定と本日の状況")));
        assertTrue(view.sections().stream().anyMatch(s -> s.heading().equals("自分のミニオン")));
    }

    @Test
    void selectionAndUpgradeTwoStepDispatch() throws Exception {
        StubRuntime rt = new StubRuntime();
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        HubPanelView view = inspect(provider);
        String secondSelect = tokenActions(view, "sl_").get(1);
        HubPanelView afterSelect = act(provider, secondSelect);
        assertEquals("選択しました", afterSelect.notice());
        // Reusing the consumed token fails with no side effect.
        HubPanelView reused = act(provider, secondSelect);
        assertTrue(reused.notice().contains("無効"), reused.notice());
        // Upgrade: CONFIRM then EXECUTE with the freshly issued token.
        HubPanelView current = inspect(provider);
        String confirmToken = tokenActions(current, "up_").get(0);
        HubPanelView confirmView = act(provider, confirmToken);
        assertTrue(confirmView.notice().contains("確認"), confirmView.notice());
        assertEquals(0, rt.dispatchCalls.get());
        String executeToken = tokenActions(confirmView, "up_").get(0);
        HubPanelView done = act(provider, executeToken);
        assertEquals("dispatch-ok", done.notice());
        assertEquals(1, rt.dispatchCalls.get());
        assertEquals("up", rt.lastDispatched.opType());
        assertEquals(100_000L, rt.lastDispatched.priceMinorOrNull());
    }

    @Test
    void staleSessionGenerationTokenRejected() throws Exception {
        StubRuntime rt = new StubRuntime();
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        HubPanelView view = inspect(provider);
        String select = tokenActions(view, "sl_").get(0);
        rt.sessionGeneration = 8L;
        HubPanelView after = act(provider, select);
        assertTrue(after.notice().contains("無効"), after.notice());
    }

    @Test
    void milestoneTypeSelectFlow() throws Exception {
        StubRuntime rt = new StubRuntime();
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        HubPanelView view = inspect(provider);
        String start = tokenActions(view, "mt_").get(0);
        HubPanelView typeSelect = act(provider, start);
        assertTrue(typeSelect.notice().contains("種類"), typeSelect.notice());
        List<String> typeTokens = tokenActions(typeSelect, "mt_");
        assertEquals(7, typeTokens.size());
        assertTrue(typeSelect.actions().size() <= 8);
        HubPanelView done = act(provider, typeTokens.get(1)); // Lumberjack slot (display order)
        assertEquals("dispatch-ok", done.notice());
        assertEquals(1, rt.dispatchCalls.get());
        assertTrue(rt.lastDispatched.targetKey().contains("lumber"), rt.lastDispatched.targetKey());
    }

    @Test
    void disabledPanelKeepsLegacyViewAndRejectsTokens() throws Exception {
        StubRuntime rt = new StubRuntime();
        rt.panelEnabled = false;
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        HubPanelView view = inspect(provider);
        assertEquals("買取レート", view.metrics().get(3).label());
        assertTrue(tokenActions(view, "up_").isEmpty());
        HubPanelView after = act(provider, "up_" + "a".repeat(26));
        assertTrue(after.notice().contains("無効"), after.notice());
        assertEquals(0, rt.dispatchCalls.get());
    }

    @Test
    void maxInputsStayWithinActionLimit() throws Exception {
        StubRuntime rt = new StubRuntime();
        rt.isAdmin = true;
        rt.data = StubRuntime.sampleData(5);
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        HubPanelView view = inspect(provider);
        assertTrue(view.actions().size() <= HubPanelView.MAX_ACTIONS, String.valueOf(view.actions().size()));
        assertFalse(view.actions().isEmpty());
        // Existing admin flow still present.
        assertTrue(view.actions().stream().anyMatch(a -> a.id().equals("run_now")));
    }
}
