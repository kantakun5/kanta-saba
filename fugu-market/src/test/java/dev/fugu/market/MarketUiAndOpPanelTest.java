package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class MarketUiAndOpPanelTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final class StubRuntime implements MarketOpHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean online = true;
        boolean permitted = true;
        boolean allowAdminPrice = true;
        final MarketBook book = new MarketBook();
        final MarketRules rules = MarketRules.defaults();
        int tickCalls;
        int fetchCalls;
        int saveCalls;

        StubRuntime() {
            book.ensure("20261203");
            book.escrowMinor = 123_456L;
            book.issuedMinor = 7_800L;
        }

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
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public boolean hasPermission(UUID playerId) {
            return permitted;
        }

        @Override
        public MarketBook book() {
            return book;
        }

        @Override
        public MarketRules rules() {
            return rules;
        }

        @Override
        public boolean allowAdminPrice() {
            return allowAdminPrice;
        }

        @Override
        public void saveBook() {
            saveCalls++;
        }

        @Override
        public void requestTick() {
            tickCalls++;
        }

        @Override
        public void requestFetch() {
            fetchCalls++;
        }
    }

    @Test
    void detailButtonsSupport10To10000AndSellAll() {
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.BUY, 10L), MarketGui.resolveDetailOrder(MarketGui.BUY_10, false, 0L));
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.BUY, 100L), MarketGui.resolveDetailOrder(MarketGui.BUY_100, false, 0L));
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.BUY, 1_000L), MarketGui.resolveDetailOrder(MarketGui.BUY_100, true, 0L));
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.BUY, 1_000L), MarketGui.resolveDetailOrder(MarketGui.BUY_1000, false, 0L));
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.BUY, 10_000L), MarketGui.resolveDetailOrder(MarketGui.BUY_10000, false, 0L));

        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.SELL, 10L), MarketGui.resolveDetailOrder(MarketGui.SELL_10, false, 0L));
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.SELL, 10_000L), MarketGui.resolveDetailOrder(MarketGui.SELL_10000, false, 0L));
        assertEquals(new MarketGui.DetailOrder(MarketBook.Side.SELL, 4_500L), MarketGui.resolveDetailOrder(MarketGui.SELL_ALL, false, 450_000L));
        assertNull(MarketGui.resolveDetailOrder(MarketGui.SELL_ALL, false, 0L));
    }

    @Test
    void opMarketRequiresAdminAndSupportsAllControlActions() {
        StubRuntime rt = new StubRuntime();
        MarketOpHubPanelProvider provider = new MarketOpHubPanelProvider(rt);
        assertEquals(Set.of("op_market"), provider.supportedEntryIds());

        UUID pid = UUID.randomUUID();
        rt.permitted = false;
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(pid, "Op", "op_market")).join();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.market.admin", denied.sections().get(0).rows().get(0).value());

        rt.permitted = true;
        HubPanelView initial = provider.inspect(HubPanelRequest.inspect(pid, "Op", "op_market")).join();
        assertSafeIds(initial);
        assertEquals("1234.56", initial.metrics().get(0).value());
        assertEquals("78.00", initial.metrics().get(1).value());
        assertNotNull(initial.input());

        // 2-step tick
        provider.act(HubPanelRequest.action(pid, "Op", "op_market", "req_tick", "")).join();
        assertEquals(0, rt.tickCalls);
        provider.act(HubPanelRequest.action(pid, "Op", "op_market", "confirm_tick", "")).join();
        assertEquals(1, rt.tickCalls);

        // 2-step fetch
        provider.act(HubPanelRequest.action(pid, "Op", "op_market", "req_fetch", "")).join();
        assertEquals(0, rt.fetchCalls);
        provider.act(HubPanelRequest.action(pid, "Op", "op_market", "confirm_fetch", "")).join();
        assertEquals(1, rt.fetchCalls);

        // 2-step band + resume
        provider.act(HubPanelRequest.action(pid, "Op", "op_market", "req_band", "FUGU")).join();
        HubPanelView banded = provider.act(HubPanelRequest.action(pid, "Op", "op_market", "confirm_band", "")).join();
        assertEquals(HubPanelView.TONE_OK, banded.noticeTone());
        assertEquals("1件", banded.metrics().get(3).value());

        HubPanelView resumed = provider.act(HubPanelRequest.action(pid, "Op", "op_market", "resume_ticker", "FUGU")).join();
        assertEquals("0件", resumed.metrics().get(3).value());

        // set_fx & clear_fx
        HubPanelView setFx = provider.act(HubPanelRequest.action(pid, "Op", "op_market", "set_fx", "USDJPY 155.0")).join();
        assertEquals(HubPanelView.TONE_OK, setFx.noticeTone());
        assertTrue(rt.book.instrument("USDJPY").admin);
        HubPanelView clearFx = provider.act(HubPanelRequest.action(pid, "Op", "op_market", "clear_fx", "USDJPY")).join();
        assertEquals(HubPanelView.TONE_OK, clearFx.noticeTone());
        assertFalse(rt.book.instrument("USDJPY").admin);
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches());
        }
    }
}
