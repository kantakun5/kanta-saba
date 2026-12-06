package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class ServerShopHubPanelProviderTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final class StubOracle implements PriceOracleService {
        String lastResetTarget;
        long pausedUntil = 0L;

        @Override
        public List<Quote> listQuotes() {
            return List.of(new Quote("minecraft:diamond", 500.0, 1L, 100L, "prop-1"));
        }

        @Override
        public Optional<Quote> getQuote(String targetId) {
            return Optional.empty();
        }

        @Override
        public ApplyResult apply(ApplyRequest request) {
            return ApplyResult.ok(1L, "ok");
        }

        @Override
        public List<BasePrice> baseTable() {
            return List.of(new BasePrice("minecraft:diamond", 500.0), new BasePrice("minecraft:iron_ingot", 20.0));
        }

        @Override
        public TableReset resetToTable(String targetId) {
            lastResetTarget = targetId;
            return new TableReset("--all".equals(targetId) ? 2 : 1, 1_900_000_000L);
        }

        @Override
        public long jevPausedUntilEpochSec() {
            return pausedUntil;
        }

        @Override
        public List<String> readyDirtyTargets(long nowEpochSec) {
            return List.of();
        }

        @Override
        public void clearDirtyTargets(List<String> targetIds) {}

        @Override
        public void clearAllDirty() {}
    }

    private static final class StubRuntime implements ServerShopHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean online = true;
        boolean usePerm = true;
        boolean adminPerm = true;
        String openedQuery;
        StubOracle oracle = new StubOracle();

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
        public boolean hasPermission(UUID playerId, String permission) {
            if (ServerShopHubPanelProvider.PERM_ADMIN.equals(permission)) {
                return adminPerm;
            }
            return usePerm;
        }

        @Override
        public List<ServerShopHubPanelProvider.SearchRow> searchCatalog(String query) {
            if (query != null && query.contains("ダイヤ")) {
                return List.of(
                        new ServerShopHubPanelProvider.SearchRow(
                                "ダイヤ", "diamond", "600.00", "400.00", true, "oracle"));
            }
            return List.of();
        }

        @Override
        public void openShopSearch(UUID playerId, String query) {
            openedQuery = query;
        }

        @Override
        public PriceOracleService oracle() {
            return oracle;
        }
    }

    @Test
    void searchPanelAndOpenGuiWorkEndToEnd() {
        StubRuntime rt = new StubRuntime();
        ServerShopHubPanelProvider provider = new ServerShopHubPanelProvider(rt);
        assertEquals(Set.of("shop_search", "op_price"), provider.supportedEntryIds());

        UUID pid = UUID.randomUUID();
        HubPanelView res =
                provider.act(HubPanelRequest.action(pid, "Taro", "shop_search", "search_go", "ダイヤ")).join();
        assertEquals("1件", res.metrics().get(1).value());
        assertEquals("open_shop_search", res.sections().get(0).rows().get(0).actionId());
        assertSafeIds(res);

        provider.act(HubPanelRequest.action(pid, "Taro", "shop_search", "open_shop_search", "")).join();
        assertEquals("ダイヤ", rt.openedQuery);

        HubPanelView cleared =
                provider.act(HubPanelRequest.action(pid, "Taro", "shop_search", "search_clear", "")).join();
        assertEquals("0件", cleared.metrics().get(1).value());
    }

    @Test
    void opPriceRequiresAdminAndTwoStepReset() {
        StubRuntime rt = new StubRuntime();
        ServerShopHubPanelProvider provider = new ServerShopHubPanelProvider(rt);
        UUID pid = UUID.randomUUID();

        rt.adminPerm = false;
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "op_price")).join();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());

        rt.adminPerm = true;
        HubPanelView reqTarget =
                provider.act(HubPanelRequest.action(pid, "Taro", "op_price", "req_reset_target", "diamond")).join();
        assertSafeIds(reqTarget);
        assertTrue(reqTarget.actions().stream().anyMatch(a -> "confirm_reset".equals(a.id())));
        assertNull(rt.oracle.lastResetTarget);

        HubPanelView confirmed =
                provider.act(HubPanelRequest.action(pid, "Taro", "op_price", "confirm_reset", "")).join();
        assertEquals("diamond", rt.oracle.lastResetTarget);
        assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());

        rt.oracle.lastResetTarget = null;
        provider.act(HubPanelRequest.action(pid, "Taro", "op_price", "req_reset_all", "")).join();
        assertNull(rt.oracle.lastResetTarget);
        provider.act(HubPanelRequest.action(pid, "Taro", "op_price", "confirm_reset_all", "")).join();
        assertEquals("--all", rt.oracle.lastResetTarget);
    }

    @Test
    void shopGuiQtyModePreservesShift16AndAdds64() {
        assertEquals(ShopGui.QtyMode.X16, ShopGui.QtyMode.X1.next());
        assertEquals(ShopGui.QtyMode.X64, ShopGui.QtyMode.X16.next());
        assertEquals(ShopGui.QtyMode.X1, ShopGui.QtyMode.X64.next());

        assertEquals(1, ShopGui.resolveClickQty(ShopGui.QtyMode.X1, false, 16));
        assertEquals(16, ShopGui.resolveClickQty(ShopGui.QtyMode.X1, true, 16));
        assertEquals(16, ShopGui.resolveClickQty(ShopGui.QtyMode.X16, false, 16));
        assertEquals(64, ShopGui.resolveClickQty(ShopGui.QtyMode.X64, false, 16));
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches());
        }
        for (HubPanelView.Section sec : view.sections()) {
            for (HubPanelView.Row row : sec.rows()) {
                if (row.hasAction()) {
                    assertTrue(SAFE_ID.matcher(row.actionId()).matches());
                }
            }
        }
    }
}
