package dev.fugu.companion.fabric.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HubMenuStateTest {

    private static HubMenuModel.MenuSnapshot sampleSnapshot(int mailboxPending) {
        HubMenuModel.Dashboard dash =
                new HubMenuModel.Dashboard("5,000 円", true, mailboxPending, 12, 24, 4, "オーバーワールド");
        List<HubMenuModel.Category> cats =
                List.of(
                        new HubMenuModel.Category("rewards", "報酬・郵便", "報酬", "minecraft:sunflower", "husbandry", "報酬系"),
                        new HubMenuModel.Category("shop", "お店・取引", "お店", "minecraft:emerald_block", "husbandry", "取引系"),
                        new HubMenuModel.Category("adventure", "冒険・移動", "冒険", "minecraft:wither_skeleton_skull", "adventure", "冒険系"),
                        new HubMenuModel.Category("gear", "持ち物・ペット", "装備", "minecraft:bundle", "adventure", "装備系"),
                        new HubMenuModel.Category("casino", "ガチャ・カジノ", "ガチャ", "minecraft:ender_chest", "end", "ガチャ系"),
                        new HubMenuModel.Category("social", "音楽・ソーシャル", "音楽", "minecraft:jukebox", "husbandry", "音楽系"));
        List<HubMenuModel.Entry> entries =
                List.of(
                        new HubMenuModel.Entry("loginreward", "rewards", "minecraft:sunflower", "ITEM", "ログイン報酬", "毎日報酬", "ログイン日数報酬", "ろぐいん まいにち", "/loginreward", false, true),
                        new HubMenuModel.Entry("daily", "rewards", "minecraft:writable_book", "ITEM", "デイリー", "今日のお題", "お題でコイン", "でいりー おだい", "/daily", false, false),
                        new HubMenuModel.Entry("fugu_claim", "rewards", "minecraft:paper", "MAILBOX_STATE", "郵便を一括受取", "未受取を一括", "アイテムとコインを受取", "ゆうびん うけとり claim", "/fugu claim", true, true),
                        new HubMenuModel.Entry("fugu_mailbox", "rewards", "minecraft:paper", "MAILBOX_STATE", "郵便一覧", "届いた郵便を確認", "受取状況を確認", "ゆうびん いちらん mailbox", "/fugu mailbox", true, false),
                        new HubMenuModel.Entry("shop", "shop", "minecraft:emerald_block", "ITEM", "サーバーショップ", "公式ショップ", "売買できます", "しょっぷ ばいばい shop", "/shop", false, true),
                        new HubMenuModel.Entry("hunt", "adventure", "minecraft:wither_skeleton_skull", "ITEM", "協力ハント", "みんなで狩り", "協力ハントに参加", "はんと かり hunt", "/hunt", false, false),
                        new HubMenuModel.Entry("raid_start", "adventure", "minecraft:lodestone", "ITEM", "レイド開始", "レイドを始める", "仲間を集めて開始", "れいど raid start", "/raid start", false, false),
                        new HubMenuModel.Entry("bag", "gear", "minecraft:bundle", "ITEM", "バッグ", "持ち物バッグ", "追加バッグを開く", "ばっぐ もちもの bag", "/bag", false, true),
                        new HubMenuModel.Entry("gacha", "casino", "minecraft:ender_chest", "ITEM", "ガチャ", "ガチャを引く", "景品を抽選", "がちゃ gacha くじ", "/gacha", false, false),
                        new HubMenuModel.Entry("jukebox_ui", "social", "minecraft:jukebox", "ITEM", "ジュークボックス", "音楽ライブラリ", "曲を選んで再生", "じゅーくぼっくす おんがく jukebox", "/jukebox ui", false, false));
        return new HubMenuModel.MenuSnapshot("home", dash, cats, entries);
    }

    @Test
    void searchMatchesHiraganaKatakanaEnglishAndMultiWordAcrossTabs() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(0));
        state.setActiveTab("gear");

        // Katakana query matches hiragana keywords across tabs
        state.setSearchQuery("ユウビン");
        List<String> mailIds = state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList();
        assertEquals(List.of("fugu_claim", "fugu_mailbox"), mailIds);

        // Case-insensitive English + commandHint + category title multi-token AND
        state.setSearchQuery("SHOP お店");
        assertEquals(List.of("shop"), state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList());

        // Full-width space separator + Katakana
        state.setSearchQuery("ジュークボックス\u3000JUKEBOX");
        assertEquals(List.of("jukebox_ui"), state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList());

        // Command hint match
        state.setSearchQuery("/raid start");
        assertEquals(List.of("raid_start"), state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList());
    }

    @Test
    void searchByOpTokensFiltersOpOnlyEntries() {
        HubMenuModel.Dashboard dash =
                new HubMenuModel.Dashboard("5,000 円", true, 0, 12, 24, 4, "オーバーワールド");
        List<HubMenuModel.Category> cats =
                List.of(
                        new HubMenuModel.Category("economy", "経済・相場", "経済", "minecraft:gold_ingot", "stone", "経済系"),
                        new HubMenuModel.Category("admin", "管理・設定", "OP専用", "minecraft:command_block", "nether", "管理機能", true));
        List<HubMenuModel.Entry> entries =
                List.of(
                        new HubMenuModel.Entry("fugu_pay", "economy", "minecraft:gold_ingot", "ITEM", "送金", "送金する", "送金", "pay", "/pay", true, false),
                        new HubMenuModel.Entry("op_core", "admin", "minecraft:command_block", "ITEM", "コア制御", "制御", "設定", "core", "/fugu", true, false, true, true));
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(new HubMenuModel.MenuSnapshot("home", dash, cats, entries));
        assertFalse(cats.get(0).opOnly());
        assertTrue(cats.get(1).opOnly());
        assertFalse(entries.get(0).opOnly());
        assertTrue(entries.get(1).opOnly());

        state.setSearchQuery("op");
        assertEquals(List.of("op_core"), state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList());
        state.setSearchQuery("OP専用");
        assertEquals(List.of("op_core"), state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList());
        state.setSearchQuery("管理");
        assertEquals(List.of("op_core"), state.visibleEntries().stream().map(HubMenuModel.Entry::id).toList());
    }

    @Test
    void homeOrdersDefaultPinsAndRecommendedWithoutDuplicatesAndPromotesPendingMailbox() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(0));

        List<String> homeIdsNoMail = state.homeEntries().stream().map(HubMenuModel.Entry::id).toList();
        assertEquals(new HashSet<>(homeIdsNoMail).size(), homeIdsNoMail.size(), "No duplicates in home");
        assertEquals(
                List.of("loginreward", "fugu_claim", "shop", "bag", "daily", "gacha", "hunt", "raid_start", "jukebox_ui"),
                homeIdsNoMail);

        // When mailboxPending > 0, fugu_claim is promoted to front and flagged for highlight
        state.applyStateUpdate(new HubMenuModel.Dashboard("5,000 円", true, 2, 12, 24, 4, "オーバーワールド"));
        List<HubMenuModel.Entry> homeWithMail = state.homeEntries();
        assertEquals("fugu_claim", homeWithMail.get(0).id());
        assertTrue(state.isPromotedMailboxEntry(homeWithMail.get(0)));
        assertEquals(Set.copyOf(homeIdsNoMail), homeWithMail.stream().map(HubMenuModel.Entry::id).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void liveDashboardUpdatePreservesTabSearchAndSelectionAndDisconnectKeepsLocalPins() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(1));
        state.setActiveTab("adventure");
        state.setSelectedEntryId("hunt");
        state.setSearchQuery("はんと");
        assertTrue(state.togglePin("gacha"));

        state.applyStateUpdate(new HubMenuModel.Dashboard("9,999 円", true, 4, 15, 30, 8, "ネザー"));
        assertEquals("adventure", state.activeTab());
        assertEquals("hunt", state.selectedEntryId());
        assertEquals("はんと", state.searchQuery());
        assertEquals("9,999 円", state.snapshot().dashboard().balanceText());
        assertEquals(4, state.snapshot().dashboard().mailboxPending());

        state.resetOnDisconnect();
        assertFalse(state.isServerSupported());
        assertNull(state.snapshot());
        assertEquals(HubMenuState.HOME_TAB, state.activeTab());
        assertNull(state.selectedEntryId());
        assertEquals("", state.searchQuery());
        assertTrue(state.isPinsCustomized());
        assertTrue(state.pinnedIds().contains("gacha"));
    }

    @Test
    void fullWidthWhitespaceSearchDoesNotRecurseAndTreatsAsNotSearching() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(0));
        state.setActiveTab("gear");
        List<HubMenuModel.Entry> expectedTab = state.tabEntries();
        assertEquals(List.of("bag"), expectedTab.stream().map(HubMenuModel.Entry::id).toList());

        state.setSearchQuery("\u3000");
        assertFalse(state.isSearching());
        assertEquals(expectedTab, state.visibleEntries());
        assertEquals(expectedTab, state.searchEntries("\u3000"));

        state.setSearchQuery("  \u3000  ");
        assertFalse(state.isSearching());
        assertEquals(expectedTab, state.visibleEntries());
    }

    @Test
    void secondApplyOpenMenuAppliesInitialTabAndClearsSearchQuery() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(0));
        state.setActiveTab("adventure");
        state.setSearchQuery("はんと");

        HubMenuModel.Dashboard dash =
                new HubMenuModel.Dashboard("7,777 円", true, 0, 20, 40, 5, "オーバーワールド");
        List<HubMenuModel.Category> cats =
                List.of(
                        new HubMenuModel.Category("rewards", "報酬・郵便", "報酬", "minecraft:sunflower", "husbandry", "報酬系"),
                        new HubMenuModel.Category("economy", "経済・相場", "経済", "minecraft:gold_ingot", "stone", "経済系"));
        List<HubMenuModel.Entry> entries =
                List.of(
                        new HubMenuModel.Entry("loginreward", "rewards", "minecraft:sunflower", "ITEM", "ログイン報酬", "毎日報酬", "ログイン日数報酬", "ろぐいん", "/loginreward", false, true),
                        new HubMenuModel.Entry("fugu_balance", "economy", "minecraft:gold_ingot", "ITEM", "残高", "所持コインを確認", "残高を確認", "ざんだか", "/fugu balance", true, false));
        state.applyOpenMenu(new HubMenuModel.MenuSnapshot("economy", dash, cats, entries));

        assertEquals("economy", state.activeTab());
        assertEquals("", state.searchQuery());
        assertFalse(state.isSearching());
        assertEquals("fugu_balance", state.selectedEntryId());
        assertEquals("fugu_balance", state.selectedEntry().orElseThrow().id());
    }

    @Test
    void emptySearchResultClearsSelectedEntry() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(0));
        assertTrue(state.selectedEntry().isPresent());

        state.setSearchQuery("存在しないコマンドxyz");
        assertTrue(state.isSearching());
        assertTrue(state.visibleEntries().isEmpty());
        assertNull(state.selectedEntryId());
        assertTrue(state.selectedEntry().isEmpty());

        // Selecting an ID outside current visible entries also returns Optional.empty()
        state.setSearchQuery("");
        state.setActiveTab("gear");
        state.setSelectedEntryId("shop");
        assertTrue(state.selectedEntry().isEmpty());
    }

    @Test
    void panelViewStateRejectsStaleResponsesAndClearsOnSelectionOrOpenMenuOrDisconnect() {
        HubMenuState state = new HubMenuState();
        state.applyOpenMenu(sampleSnapshot(2));
        state.setSelectedEntryId("fugu_claim");
        state.markPanelLoading("fugu_claim");
        state.setNarrowInspectorOpen(true);
        assertTrue(state.isLoadingPanel("fugu_claim"));
        assertNull(state.activePanelView());

        // Stale response for another entry is ignored
        HubMenuModel.PanelView stale =
                new HubMenuModel.PanelView("fugu_mailbox", "郵便一覧", "", "", "info", List.of(), List.of(), List.of(), "", "info");
        assertFalse(state.applyPanelView(stale));
        assertNull(state.activePanelView());
        assertTrue(state.isLoadingPanel("fugu_claim"));

        // Matching response applies and clears loading
        HubMenuModel.PanelView claimView =
                new HubMenuModel.PanelView("fugu_claim", "郵便一括受取", "", "未受取 2件", "warn", List.of(), List.of(), List.of(), "", "info");
        assertTrue(state.applyPanelView(claimView));
        assertEquals(claimView, state.activePanelView());
        assertNull(state.loadingEntryId());

        // Refreshing the same entry keeps activePanelView while loading
        state.markPanelLoading("fugu_claim");
        assertEquals(claimView, state.activePanelView());
        assertTrue(state.isLoadingPanel("fugu_claim"));

        // Re-selecting the same entry keeps both
        state.setSelectedEntryId("fugu_claim");
        assertEquals(claimView, state.activePanelView());
        assertTrue(state.isLoadingPanel("fugu_claim"));

        // Switching entry clears mismatched panel view and loading
        state.setSelectedEntryId("fugu_mailbox");
        assertNull(state.activePanelView());
        assertNull(state.loadingEntryId());

        // Tab switch clears narrowInspectorOpen and mismatched panel state
        state.markPanelLoading("fugu_mailbox");
        state.setActiveTab("shop");
        assertFalse(state.isNarrowInspectorOpen());
        assertNull(state.loadingEntryId());

        // applyOpenMenu and resetOnDisconnect reset all panel state
        state.setSelectedEntryId("shop");
        state.setNarrowInspectorOpen(true);
        state.applyOpenMenu(sampleSnapshot(0));
        assertFalse(state.isNarrowInspectorOpen());
        assertNull(state.activePanelView());
        assertNull(state.loadingEntryId());

        state.setNarrowInspectorOpen(true);
        state.resetOnDisconnect();
        assertFalse(state.isNarrowInspectorOpen());
        assertNull(state.activePanelView());
        assertNull(state.loadingEntryId());
    }

    @Test
    void focusEntrySelectsVisibleOnHomeOrSwitchesToCategoryTab() {
        HubMenuState state = new HubMenuState();
        assertFalse(state.focusEntry("shop"));

        state.applyOpenMenu(sampleSnapshot(0));
        state.setSearchQuery("はんと");
        // shop is default-pinned on home -> stays on home tab, clears search, selects shop.
        assertTrue(state.focusEntry("shop"));
        assertEquals(HubMenuState.HOME_TAB, state.activeTab());
        assertEquals("", state.searchQuery());
        assertEquals("shop", state.selectedEntryId());
        assertEquals("shop", state.selectedEntry().orElseThrow().id());

        // When on a tab where gacha is not visible -> switches to its category tab (casino) and selects it.
        state.setActiveTab("gear");
        assertTrue(state.focusEntry("gacha"));
        assertEquals("casino", state.activeTab());
        assertEquals("gacha", state.selectedEntryId());
        assertEquals("gacha", state.selectedEntry().orElseThrow().id());

        // Unknown or blank id fails cleanly without disturbing selection.
        assertFalse(state.focusEntry("unknown_id"));
        assertFalse(state.focusEntry(""));
        assertFalse(state.focusEntry(null));
        assertEquals("gacha", state.selectedEntryId());

        // Entry whose category is not a valid tab must fail atomically without mutating state.
        HubMenuModel.Dashboard dash =
                new HubMenuModel.Dashboard("1,000 円", true, 0, 1, 1, 1, "オーバーワールド");
        HubMenuModel.MenuSnapshot orphanSnap =
                new HubMenuModel.MenuSnapshot(
                        "gear",
                        dash,
                        List.of(new HubMenuModel.Category("gear", "装備", "装備", "minecraft:bundle", "adventure", "装備")),
                        List.of(
                                new HubMenuModel.Entry("bag", "gear", "minecraft:bundle", "ITEM", "バッグ", "バッグ", "バッグ", "bag", "/bag", false, true),
                                new HubMenuModel.Entry("orphan", "missing_cat", "minecraft:paper", "ITEM", "孤立", "孤立", "孤立", "orphan", "/orphan", false, false)));
        state.applyOpenMenu(orphanSnap);
        state.setSearchQuery("bag");
        assertFalse(state.focusEntry("orphan"));
        assertEquals("gear", state.activeTab());
        assertEquals("bag", state.searchQuery());
        assertEquals("bag", state.selectedEntryId());
    }
}
