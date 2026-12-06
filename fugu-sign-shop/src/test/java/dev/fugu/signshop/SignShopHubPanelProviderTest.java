package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

class SignShopHubPanelProviderTest {
    @Test
    void paginationMathClampsBounds() {
        assertEquals(1, SignShopHubPanelProvider.totalPages(0));
        assertEquals(1, SignShopHubPanelProvider.totalPages(8));
        assertEquals(2, SignShopHubPanelProvider.totalPages(9));
        assertEquals(3, SignShopHubPanelProvider.totalPages(20));

        assertEquals(1, SignShopHubPanelProvider.clampPage(0, 3));
        assertEquals(2, SignShopHubPanelProvider.clampPage(2, 3));
        assertEquals(3, SignShopHubPanelProvider.clampPage(99, 3));
        assertEquals(1, SignShopHubPanelProvider.clampPage(5, 1));
    }

    @Test
    void listViewShowsKpisRowsAndPageButtonStates() {
        List<SignShopHubPanelProvider.ShopViewEntry> entries =
                List.of(
                        new SignShopHubPanelProvider.ShopViewEntry(
                                "ダイヤモンド", "120.00", ShopMode.SELL, 16, "alice", "world", 10, 64, 20),
                        new SignShopHubPanelProvider.ShopViewEntry(
                                "鉄インゴット", "10.00", ShopMode.BUY, 0, "alice", "world", 12, 64, 20),
                        new SignShopHubPanelProvider.ShopViewEntry(
                                "小麦", "2.50 ★", ShopMode.SELL, -1, "alice", "world", 1000, 64, 1000));

        HubPanelView page1 =
                SignShopHubPanelProvider.buildListView(10, 4, 1, 2, 2, entries);
        assertEquals("fugushop_list", page1.entryId());
        assertEquals(4, page1.metrics().size());
        assertEquals("10件", page1.metrics().get(0).value());
        assertEquals("4件", page1.metrics().get(1).value());
        assertEquals("1 / 2", page1.metrics().get(2).value());
        assertEquals("2%", page1.metrics().get(3).value());
        assertFalse(page1.actions().get(0).enabled());
        assertTrue(page1.actions().get(1).enabled());

        List<HubPanelView.Row> rows = page1.sections().get(0).rows();
        assertEquals(3, rows.size());
        assertEquals(HubPanelView.TONE_OK, rows.get(0).tone());
        assertTrue(rows.get(0).subtext().contains("在庫 16"));
        assertEquals(HubPanelView.TONE_WARN, rows.get(1).tone());
        assertTrue(rows.get(1).subtext().contains("売り切れ") || rows.get(1).subtext().contains("満杯"));
        assertEquals(HubPanelView.TONE_INFO, rows.get(2).tone());
        assertTrue(rows.get(2).subtext().contains("未読込チャンク"));

        HubPanelView page2 =
                SignShopHubPanelProvider.buildListView(10, 4, 2, 2, 2, entries);
        assertTrue(page2.actions().get(0).enabled());
        assertFalse(page2.actions().get(1).enabled());
    }

    @Test
    void browseViewIncludesOwnerAndHandlesEmpty() {
        List<SignShopHubPanelProvider.ShopViewEntry> entries =
                List.of(
                        new SignShopHubPanelProvider.ShopViewEntry(
                                "焼いた牛肉", "5.00", ShopMode.SELL, 64, "bob", "world", 5, 70, -10));
        HubPanelView browse = SignShopHubPanelProvider.buildBrowseView(1, 1, 1, 2, entries);
        assertEquals("fugushop_browse", browse.entryId());
        assertEquals(3, browse.metrics().size());
        assertTrue(browse.sections().get(0).rows().get(0).subtext().contains("店主: bob"));
        assertFalse(browse.actions().get(0).enabled());
        assertFalse(browse.actions().get(1).enabled());

        HubPanelView empty = SignShopHubPanelProvider.buildBrowseView(0, 1, 1, 2, List.of());
        assertEquals("0件", empty.metrics().get(0).value());
        assertEquals("公開ショップなし", empty.sections().get(0).rows().get(0).label());

        assertEquals(-1, SignShopHubPanelProvider.pageDelta("page_prev"));
        assertEquals(1, SignShopHubPanelProvider.pageDelta("page_next"));
        assertEquals(0, SignShopHubPanelProvider.pageDelta("unknown"));

        HubPanelView denied = SignShopHubPanelProvider.permissionDeniedView("fugushop_list");
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.signshop.use", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void listEditBrowseSearchOpViewAndRefreshPermissionWorkSafely() {
        Pattern safe = Pattern.compile("[a-z0-9_]{1,32}");
        SignShopHubPanelProvider.ShopViewEntry selected =
                new SignShopHubPanelProvider.ShopViewEntry(
                        UUID.randomUUID(),
                        "ダイヤモンド",
                        "120.00",
                        ShopMode.SELL,
                        16,
                        "alice",
                        "world",
                        10,
                        64,
                        20);
        HubPanelView listWithSelection =
                SignShopHubPanelProvider.buildListView(
                        1,
                        1,
                        1,
                        1,
                        2,
                        List.of(selected),
                        selected,
                        true,
                        "削除確認",
                        HubPanelView.TONE_WARN);
        assertEquals("select_s_0", listWithSelection.sections().get(0).rows().get(0).actionId());
        assertEquals(2, listWithSelection.sections().size());
        assertTrue(listWithSelection.actions().stream().anyMatch(a -> "confirm_remove".equals(a.id())));
        assertTrue(listWithSelection.actions().stream().anyMatch(a -> "cancel_confirm".equals(a.id())));
        assertSafeIds(safe, listWithSelection);

        HubPanelView browseSearch =
                SignShopHubPanelProvider.buildBrowseView(
                        1, 5, 1, 1, 2, List.of(selected), "ダイヤ", "", HubPanelView.TONE_INFO);
        assertTrue(browseSearch.input() != null && "ダイヤ".equals(browseSearch.input().value()));
        assertTrue(browseSearch.actions().stream().anyMatch(a -> "search_apply".equals(a.id())));
        assertTrue(browseSearch.actions().stream().anyMatch(a -> "search_clear".equals(a.id()) && a.enabled()));
        assertSafeIds(safe, browseSearch);

        HubPanelView opNormal =
                SignShopHubPanelProvider.buildOpView(5, 3, 2, 1, false, false, "", HubPanelView.TONE_INFO);
        assertTrue(opNormal.actions().stream().anyMatch(a -> "req_refresh".equals(a.id())));
        assertSafeIds(safe, opNormal);

        HubPanelView opConfirm =
                SignShopHubPanelProvider.buildOpView(5, 3, 2, 1, false, true, "確認", HubPanelView.TONE_WARN);
        assertTrue(opConfirm.actions().stream().anyMatch(a -> "confirm_refresh".equals(a.id())));
        assertSafeIds(safe, opConfirm);

        HubPanelView opDenied = SignShopHubPanelProvider.adminDeniedView();
        assertEquals("fugu.signshop.admin", opDenied.sections().get(0).rows().get(0).value());

        CommandSender normalSender = senderWith(false, false);
        CommandSender adminSender = senderWith(true, false);
        CommandSender opSender = senderWith(false, true);
        assertFalse(SignShopPlugin.canRefresh(normalSender));
        assertTrue(SignShopPlugin.canRefresh(adminSender));
        assertTrue(SignShopPlugin.canRefresh(opSender));
    }

    private static void assertSafeIds(Pattern safe, HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(safe.matcher(action.id()).matches());
        }
        for (HubPanelView.Section sec : view.sections()) {
            for (HubPanelView.Row row : sec.rows()) {
                if (row.hasAction()) {
                    assertTrue(safe.matcher(row.actionId()).matches());
                }
            }
        }
    }

    private static CommandSender senderWith(boolean adminPerm, boolean op) {
        return (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hasPermission" -> adminPerm && "fugu.signshop.admin".equals(args[0]);
                    case "isOp" -> op;
                    default -> false;
                });
    }
}
