package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelView;
import java.util.List;
import org.junit.jupiter.api.Test;

class VillagerHubPanelProviderTest {
    private static final List<VillagerHubPanelProvider.TraderCatalogEntry> CATALOG =
            List.of(
                    new VillagerHubPanelProvider.TraderCatalogEntry(
                            "weapons",
                            "武器屋 ガルド",
                            "WEAPONSMITH",
                            17,
                            1.25,
                            false,
                            6,
                            1,
                            "なじみ",
                            "2%",
                            List.of("STONE_SWORD", "IRON_SWORD", "DIAMOND_SWORD")),
                    new VillagerHubPanelProvider.TraderCatalogEntry(
                            "blackmarket",
                            "闇市 ゼロ",
                            "NITWIT",
                            18,
                            1.60,
                            true,
                            0,
                            0,
                            "初対面",
                            "0%",
                            List.of("NETHER_STAR")));

    @Test
    void noTargetVillagerShowsUniqueCatalogAndTipInsteadOfEmptyError() {
        HubPanelView view =
                VillagerHubPanelProvider.buildView(
                        VillagerHubPanelProvider.ViewMode.TARGET, null, CATALOG, "");

        assertEquals("villager_prices", view.entryId());
        assertEquals("ユニーク行商人カタログ", view.statusBadge());
        assertEquals(HubPanelView.TONE_INFO, view.statusTone());
        assertEquals(2, view.sections().size());
        assertEquals(
                "村人に視線を合わせて再読込すると個別取引価格も確認できます",
                view.sections().get(0).rows().get(0).subtext());
        List<HubPanelView.Row> catalogRows = view.sections().get(1).rows();
        assertEquals(2, catalogRows.size());
        assertEquals("武器屋 ガルド", catalogRows.get(0).label());
        assertEquals("17品", catalogRows.get(0).value());
        assertTrue(catalogRows.get(0).subtext().contains("STONE_SWORD"));
        assertTrue(catalogRows.get(1).subtext().contains("全品買取"));
    }

    @Test
    void targetVillagerShowsLiveOffersFirstAndCatalogSecond() {
        VillagerHubPanelProvider.TargetVillagerInfo target =
                new VillagerHubPanelProvider.TargetVillagerInfo(
                        "武器屋 ガルド",
                        "武器屋",
                        5,
                        true,
                        1,
                        "なじみ",
                        List.of(
                                new VillagerHubPanelProvider.TradeOfferEntry(
                                        "DIAMOND_SWORD", "500.00 ふぐコイン", "回数 0/4", false, false),
                                new VillagerHubPanelProvider.TradeOfferEntry(
                                        "NETHERITE_SWORD",
                                        "未解放 (Tier 4)",
                                        "なじみ度を上げると解放されます",
                                        false,
                                        true)));

        HubPanelView targetView =
                VillagerHubPanelProvider.buildView(
                        VillagerHubPanelProvider.ViewMode.TARGET, target, CATALOG, "");
        assertEquals(HubPanelView.TONE_OK, targetView.statusTone());
        assertEquals(2, targetView.sections().size());
        assertTrue(targetView.sections().get(0).heading().contains("武器屋 ガルド"));
        assertEquals(2, targetView.sections().get(0).rows().size());
        assertEquals(HubPanelView.TONE_OK, targetView.sections().get(0).rows().get(0).tone());
        assertEquals(HubPanelView.TONE_INFO, targetView.sections().get(0).rows().get(1).tone());
        assertTrue(targetView.actions().get(1).enabled());

        HubPanelView allView =
                VillagerHubPanelProvider.buildView(
                        VillagerHubPanelProvider.ViewMode.ALL, target, CATALOG, "");
        assertEquals("ユニーク行商人カタログ", allView.statusBadge());
        assertFalse(allView.actions().get(1).enabled());

        HubPanelView denied = VillagerHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.villager.use", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void repViewAndQuotePreviewAreRenderedWithInlineInput() {
        List<VillagerHubPanelProvider.TraderCatalogEntry> richCatalog =
                List.of(
                        new VillagerHubPanelProvider.TraderCatalogEntry(
                                "weapons",
                                "武器屋 ガルド",
                                "WEAPONSMITH",
                                17,
                                1.25,
                                false,
                                6,
                                2,
                                "得意先",
                                "4%",
                                List.of("DIAMOND_SWORD"),
                                75,
                                140,
                                3,
                                "納品済み",
                                2,
                                5));
        VillagerHubPanelProvider.QuotePreview quote =
                new VillagerHubPanelProvider.QuotePreview(
                        "DIAMOND", "minecraft:diamond", "450.00 ふぐコイン", "oracle v12");

        HubPanelView repView =
                VillagerHubPanelProvider.buildView(
                        VillagerHubPanelProvider.ViewMode.REP,
                        null,
                        richCatalog,
                        quote,
                        "見積OK",
                        HubPanelView.TONE_OK);

        assertEquals("なじみ度・納品状況", repView.statusBadge());
        assertEquals("アイテムID見積（例: DIAMOND）", repView.input().placeholder());
        assertEquals("DIAMOND", repView.input().value());
        assertEquals(4, repView.actions().size());
        assertEquals(VillagerHubPanelProvider.ACTION_VIEW_REP, repView.actions().get(2).id());
        assertFalse(repView.actions().get(2).enabled());
        assertEquals(VillagerHubPanelProvider.ACTION_QUOTE_ITEM, repView.actions().get(3).id());
        assertEquals("minecraft:diamond", repView.sections().get(0).rows().get(0).label());
        assertEquals("450.00 ふぐコイン", repView.sections().get(0).rows().get(0).value());
        String repSubtext = repView.sections().get(1).rows().get(0).subtext();
        assertTrue(repSubtext.contains("本日購入上限 3回"));
        assertTrue(repSubtext.contains("納品済み"));
        assertTrue(repSubtext.contains("売却評価 2/5"));
    }

    @Test
    void opVillagerViewIncludesSelectableTradersAndTwoStepConfirmation() {
        List<TraderDefinition> defs =
                List.of(
                        new TraderDefinition(
                                "weapons",
                                "武器屋 ガルド",
                                "武器屋",
                                "WEAPONSMITH",
                                "PLAINS",
                                "trader_weapons",
                                1.25,
                                false,
                                List.of(),
                                List.of(),
                                List.of()));

        HubPanelView normal =
                VillagerHubPanelProvider.buildOpView(
                        true, java.util.Set.of("trader_weapons"), defs, "weapons", null, "Steve 10");
        assertEquals("op_villager", normal.entryId());
        assertTrue(normal.title().contains("OP専用"));
        assertEquals("select_tr_0", normal.sections().get(0).rows().get(0).actionId());
        assertEquals(5, normal.actions().size());
        assertEquals(VillagerHubPanelProvider.ACTION_REQ_SPAWN, normal.actions().get(0).id());
        assertEquals("Steve 10", normal.input().value());

        HubPanelView confirm =
                VillagerHubPanelProvider.buildOpView(
                        true,
                        java.util.Set.of("trader_weapons"),
                        defs,
                        "weapons",
                        new VillagerHubPanelProvider.PendingOpConfirm(
                                VillagerHubPanelProvider.PendingOpAction.SPAWN, "weapons"),
                        "");
        assertEquals(2, confirm.actions().size());
        assertEquals(VillagerHubPanelProvider.ACTION_CONFIRM_SPAWN, confirm.actions().get(0).id());
        assertEquals(VillagerHubPanelProvider.ACTION_CANCEL_OP, confirm.actions().get(1).id());

        HubPanelView denied = VillagerHubPanelProvider.opPermissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.villager.admin", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void nonAdminTabCompletionHidesOpSubcommands() {
        List<String> nonAdmin = FuguVillagerCommand.tabCompleteSubcommands(false, "");
        assertTrue(nonAdmin.contains("status"));
        assertTrue(nonAdmin.contains("prices"));
        assertTrue(nonAdmin.contains("quote"));
        assertTrue(nonAdmin.contains("traders"));
        assertTrue(nonAdmin.contains("rep"));
        assertFalse(nonAdmin.contains("spawn"));
        assertFalse(nonAdmin.contains("remove"));
        assertFalse(nonAdmin.contains("restock"));
        assertFalse(nonAdmin.contains("reload"));
        assertFalse(nonAdmin.contains("models"));
        assertFalse(nonAdmin.contains("repadd"));
        assertFalse(nonAdmin.contains("represet"));
        assertFalse(nonAdmin.contains("spawn-smoke"));

        List<String> admin = FuguVillagerCommand.tabCompleteSubcommands(true, "re");
        assertTrue(admin.contains("rep"));
        assertTrue(admin.contains("remove"));
        assertTrue(admin.contains("restock"));
        assertTrue(admin.contains("reload"));
        assertTrue(admin.contains("repadd"));
        assertTrue(admin.contains("represet"));
    }
}
