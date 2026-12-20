package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class HubCatalogTest {
    private static final List<String> CATEGORY_IDS =
            List.of(
                    "rewards",
                    "shop",
                    "economy",
                    "combat",
                    "adventure",
                    "gear",
                    "casino",
                    "social",
                    "settings");

    @Test
    void ninePlayerCategoriesAndAdminOpCategoryKeepLockedOrderAndPresentation() {
        List<HubCategory> playerCategories = HubCatalog.playerCategories();
        assertEquals(9, playerCategories.size());
        assertEquals(CATEGORY_IDS, playerCategories.stream().map(HubCategory::id).toList());
        for (HubCategory category : playerCategories) {
            assertFalse(category.opOnly(), "player category should not be opOnly: " + category.id());
        }

        List<HubCategory> categories = HubCatalog.categories();
        assertEquals(10, categories.size());
        assertEquals("admin", categories.get(9).id());
        assertTrue(categories.get(9).opOnly());
        assertTrue(HubCatalog.isOpCategory("admin"));
        assertFalse(HubCatalog.isOpCategory("rewards"));
        assertFalse(HubCatalog.isOpCategory("does_not_exist"));

        HubCategory rewards = HubCatalog.category("rewards").orElseThrow();
        assertEquals("報酬・郵便", rewards.title());
        assertEquals("報酬", rewards.shortTitle());
        assertEquals("SUNFLOWER", rewards.material());
        assertEquals("husbandry", rewards.background());
        assertEquals("minecraft:sunflower", rewards.icon());
        assertFalse(rewards.description().isBlank());

        HubCategory casino = HubCatalog.category("casino").orElseThrow();
        assertEquals("ENDER_CHEST", casino.material());
        assertEquals("end", casino.background());

        HubCategory adventure = HubCatalog.category("adventure").orElseThrow();
        assertEquals("WITHER_SKELETON_SKULL", adventure.material());
        assertEquals("adventure", adventure.background());
    }

    @Test
    void eightyNineEntriesAreCompleteAndCorrectlyCategorised() {
        List<HubCatalog.Entry> entries = HubCatalog.entries();
        assertEquals(89, entries.size());

        Set<String> ids = new HashSet<>();
        for (HubCatalog.Entry entry : entries) {
            assertTrue(ids.add(entry.id()), "duplicate id " + entry.id());
            assertTrue(
                    HubCatalog.category(entry.categoryId()).isPresent(),
                    "unknown category for " + entry.id());
            assertFalse(entry.material().isBlank(), "material " + entry.id());
            assertTrue(
                    "ITEM".equals(entry.iconKind()) || "MAILBOX_STATE".equals(entry.iconKind()),
                    "iconKind " + entry.id());
            assertFalse(entry.title().isBlank(), "title " + entry.id());
            assertFalse(entry.summary().isBlank(), "summary " + entry.id());
            assertFalse(entry.detail().isBlank(), "detail " + entry.id());
            assertFalse(entry.keywords().isBlank(), "keywords " + entry.id());
            assertFalse(entry.command().isBlank(), "command " + entry.id());
            // B-240 cooking summary is intentionally 25 chars (40種/AI/スタジオ/器具ショップ).
            assertTrue(
                    entry.summary().length() <= 22 || "cooking".equals(entry.id()),
                    "summary too long: " + entry.id());
            // B-234b-2 TV detail is intentionally 66 chars (3 sizes + prices).
            assertTrue(
                    entry.detail().length() <= 56 || "fugu_tv".equals(entry.id()),
                    "detail too long: " + entry.id());
            assertTrue(entry.commandHint().startsWith("/"), "commandHint " + entry.id());
            if (entry.opOnly()) {
                assertEquals("admin", entry.categoryId(), "opOnly must belong to admin: " + entry.id());
            } else {
                assertFalse("admin".equals(entry.categoryId()), "admin entry must be opOnly: " + entry.id());
            }
        }

        assertEquals(6, HubCatalog.entriesIn("rewards").size());
        assertEquals(6, HubCatalog.entriesIn("shop").size());
        assertEquals(9, HubCatalog.entriesIn("economy").size());
        assertEquals(9, HubCatalog.entriesIn("combat").size());
        assertEquals(11, HubCatalog.entriesIn("adventure").size());
        assertEquals(7, HubCatalog.entriesIn("gear").size());
        assertEquals(6, HubCatalog.entriesIn("casino").size());
        assertEquals(10, HubCatalog.entriesIn("social").size());
        assertEquals(5, HubCatalog.entriesIn("settings").size());
        assertEquals(20, HubCatalog.entriesIn("admin").size());

        Set<String> validBackgrounds =
                Set.of("stone", "husbandry", "adventure", "nether", "end");
        for (HubCategory category : HubCatalog.categories()) {
            Material.valueOf(category.material());
            assertTrue(
                    validBackgrounds.contains(category.background()),
                    "invalid background " + category.background());
            assertEquals(category.id(), HubGui.normalizeTab(category.id()));
        }
        for (HubCatalog.Entry entry : entries) {
            Material.valueOf(entry.material());
        }
        assertEquals(HubCatalog.HOME, HubGui.normalizeTab(null));
        assertEquals(HubCatalog.HOME, HubGui.normalizeTab(""));
        assertEquals(HubCatalog.HOME, HubGui.normalizeTab("   "));
        assertEquals(HubCatalog.HOME, HubGui.normalizeTab("HOME"));
        assertEquals(HubCatalog.HOME, HubGui.normalizeTab("does_not_exist"));
        assertEquals("economy", HubGui.normalizeTab("economy"));
        assertTrue(HubCatalog.byId(null).isEmpty());
        assertTrue(HubCatalog.byId("  ").isEmpty());
        assertTrue(HubCatalog.category(null).isEmpty());
        assertTrue(HubCatalog.category("  ").isEmpty());
        assertTrue(HubCatalog.entriesIn(null).isEmpty());
    }

    @Test
    void coversEveryPlayerFacingCommand() {
        Set<String> commands =
                HubCatalog.entries().stream()
                        .map(HubCatalog.Entry::command)
                        .collect(Collectors.toSet());
        for (String need :
                new String[] {
                    "loginreward",
                    "onlinebonus",
                    "daily",
                    "achievements",
                    "fugu claim",
                    "fugu mailbox",
                    "shop",
                    "fugushop list",
                    "fugushop gui",
                    "fuguvillager prices",
                    "trade",
                    "auction",
                    "fugu balance",
                    "kabu",
                    "kabu news",
                    "kasegi",
                    "bukka",
                    "tax",
                    "baltop",
                    "minionsell",
                    "life",
                    "jobs browse",
                    "jobskill",
                    "class",
                    "loadout",
                    "skillforge",
                    "passives",
                    "runes",
                    "progress",
                    "hunt",
                    "fish",
                    "raid",
                    "raid ui",
                    "raid start",
                    "raid join",
                    "raid status",
                    "rtp",
                    "mirror",
                    "difficulty",
                    "map",
                    "bag",
                    "craftlevel",
                    "deathkeep",
                    "deathcoords",
                    "pet",
                    "cook",
                    "casino",
                    "gacha",
                    "blackjack",
                    "coinflip",
                    "slot odds",
                    "casino slot",
                    "jukebox ui",
                    "jukebox ui sync",
                    "soundboard",
                    "matome",
                    "coords gui",
                    "media status",
                    "party",
                    "tv",
                    "hud",
                    "hud layout",
                    "chatsound",
                    "onboarding guide",
                    "guide"
                }) {
            assertTrue(commands.contains(need), "missing " + need);
        }

        HubCatalog.Entry bukka = HubCatalog.byId("bukka").orElseThrow();
        assertEquals("BREAD", bukka.material());
        assertEquals("", bukka.plugin());
        assertEquals("fugu.bukka.use", bukka.permission());
        assertEquals("/bukka", bukka.commandHint());

        HubCatalog.Entry tax = HubCatalog.byId("tax").orElseThrow();
        assertEquals("FuguJobsBridge", tax.plugin());
        assertEquals("fugu.tax.use", tax.permission());

        HubCatalog.Entry soundboard = HubCatalog.byId("soundboard").orElseThrow();
        assertEquals("FuguSoundboard", soundboard.plugin());
        assertEquals("GOAT_HORN", soundboard.material());

        // Unimplemented or redundant entries must stay absent.
        assertTrue(HubCatalog.byId("fugu_pay").isEmpty());
        assertTrue(HubCatalog.byId("fugu_packs").isEmpty());
        assertTrue(HubCatalog.byId("deathkeep_upgrade").isEmpty());
        assertTrue(HubCatalog.byId("pet_upgrade").isEmpty());

        HubCatalog.Entry slotPlay = HubCatalog.byId("slot_play").orElseThrow();
        assertEquals("casino slot", slotPlay.command());
        assertFalse(slotPlay.keepOpen());
    }

    @Test
    void onboardingGuideEntryInSettingsMatchesB239Contract() {
        HubCatalog.Entry guide = HubCatalog.byId("onboarding_guide").orElseThrow();
        assertEquals("settings", guide.categoryId());
        assertEquals("WRITABLE_BOOK", guide.material());
        assertEquals("ITEM", guide.iconKind());
        assertEquals("minecraft:writable_book", guide.icon());
        assertEquals("ようこそ画面・最初の一歩を見る", guide.title());
        assertEquals("ようこそ画面を再表示", guide.summary());
        assertEquals("ようこそ画面と最初の一歩の進み具合をもう一度見られます", guide.detail());
        assertEquals(
                "ようこそ がめん はじめ いっぽ onboarding guide ようこそ画面 最初の一歩",
                guide.keywords());
        assertEquals("onboarding guide", guide.command());
        assertEquals("/onboarding guide", guide.commandHint());
        assertEquals("FuguPlayerUx", guide.plugin());
        assertEquals("fugu.onboarding.use", guide.permission());
        assertFalse(guide.keepOpen());
        assertFalse(guide.defaultPinned());
        assertFalse(guide.opOnly());
        assertTrue(
                HubCatalog.entriesIn("settings").stream()
                        .anyMatch(entry -> "onboarding_guide".equals(entry.id())),
                "onboarding_guide must be listed in settings");
        assertFalse(
                HubCatalog.HOME_RECOMMENDED.contains("onboarding_guide"),
                "HOME_RECOMMENDED must stay unchanged (B-236 unimplemented)");
        // Plugin-backed visibility: hidden when FuguPlayerUx is absent (same guard as other entries).
        assertFalse(
                HubGui.matchesAnyPlugin(name -> false, guide.plugin()),
                "onboarding_guide must be hidden when FuguPlayerUx is absent");
        assertTrue(
                HubGui.matchesAnyPlugin(name -> "FuguPlayerUx".equals(name), guide.plugin()),
                "onboarding_guide must be visible when FuguPlayerUx is enabled");
    }

    @Test
    void adventureGuideEntryInSettingsMatchesB287Contract() {
        HubCatalog.Entry guide = HubCatalog.byId("adventure_guide").orElseThrow();
        assertEquals("settings", guide.categoryId());
        assertEquals("COMPASS", guide.material());
        assertEquals("ITEM", guide.iconKind());
        assertEquals("minecraft:compass", guide.icon());
        assertEquals("冒険ガイド", guide.title());
        assertEquals("7章のチュートリアルと次の一歩", guide.summary());
        assertEquals("全7章の冒険ガイドで次にやることを確認できます。達成は実績報酬つき", guide.detail());
        assertEquals(
                "ぼうけん がいど ちゅーとりある guide tutorial つぎの いっぽ じっせき",
                guide.keywords());
        assertEquals("guide", guide.command());
        assertEquals("/guide", guide.commandHint());
        assertEquals("FuguPlayerUx", guide.plugin());
        assertEquals("fugu.guide.use", guide.permission());
        assertFalse(guide.keepOpen());
        assertFalse(guide.defaultPinned());
        assertFalse(guide.opOnly());
        assertTrue(
                HubCatalog.entriesIn("settings").stream()
                        .anyMatch(entry -> "adventure_guide".equals(entry.id())),
                "adventure_guide must be listed in settings");
        assertFalse(
                HubCatalog.HOME_RECOMMENDED.contains("adventure_guide"),
                "HOME_RECOMMENDED must stay unchanged (B-287)");
        assertFalse(
                HubGui.matchesAnyPlugin(name -> false, guide.plugin()),
                "adventure_guide must be hidden when FuguPlayerUx is absent");
        assertTrue(
                HubGui.matchesAnyPlugin(name -> "FuguPlayerUx".equals(name), guide.plugin()),
                "adventure_guide must be visible when FuguPlayerUx is enabled");
    }

    @Test
    void cookingEntryInGearMatchesB240Contract() {
        HubCatalog.Entry cooking = HubCatalog.byId("cooking").orElseThrow();
        assertEquals("gear", cooking.categoryId());
        assertEquals("CAMPFIRE", cooking.material());
        assertEquals("ITEM", cooking.iconKind());
        assertEquals("グルメ料理", cooking.title());
        assertEquals("図鑑40種・AI創作・見た目スタジオ・器具ショップ", cooking.summary());
        assertEquals(
                "定番40種＆AI創作料理、6大調理器具、シェフ手帳、見た目スタジオを専用UIで操作できます",
                cooking.detail());
        assertEquals("りょうり ぐるめ ずかん ちょーり ふらいぱん cook cooking ryori", cooking.keywords());
        assertEquals("cook", cooking.command());
        assertEquals("FuguCooking", cooking.plugin());
        assertEquals("fugu.cooking.use", cooking.permission());
        assertTrue(cooking.keepOpen());
        assertFalse(cooking.defaultPinned());
        assertFalse(cooking.opOnly());
        assertTrue(
                HubCatalog.category("gear").orElseThrow().description().contains("料理"),
                "gear description must mention cooking");
    }

    @Test
    void fishingEntryMatchesB255SixtySevenSpeciesContract() {
        HubCatalog.Entry fishing = HubCatalog.byId("fishing").orElseThrow();
        assertEquals("adventure", fishing.categoryId());
        assertEquals("FISHING_ROD", fishing.material());
        assertEquals("ITEM", fishing.iconKind());
        assertEquals("本格釣り", fishing.title());
        assertEquals("図鑑・水槽・大会・魚市場", fishing.summary());
        assertEquals(
                "67種の魚図鑑・拠点水槽・10分大会・魚市場を専用UIで楽しめます",
                fishing.detail());
        assertEquals("fish", fishing.command());
        assertEquals("FuguFishing", fishing.plugin());
        assertEquals("fugu.fishing.use", fishing.permission());
        assertTrue(fishing.keepOpen());
        assertFalse(fishing.defaultPinned());
        assertFalse(fishing.opOnly());
    }

    @Test
    void lifeEntryInEconomyMatchesB245cContractAndPluginGuard() {
        HubCatalog.Entry life = HubCatalog.byId("life").orElseThrow();
        assertEquals("economy", life.categoryId());
        assertEquals("WHEAT", life.material());
        assertEquals("ITEM", life.iconKind());
        assertEquals("minecraft:wheat", life.icon());
        assertEquals("生活職ハブ", life.title());
        assertEquals("生活職7職・依頼・育成を確認", life.summary());
        assertEquals(
                "メイン2枠やギルド依頼の状況を生活職専用画面で確認できます",
                life.detail());
        assertEquals("せいかつしょく はぶ life しょくぎょう ぎるど いらい", life.keywords());
        assertEquals("life", life.command());
        assertEquals("/life", life.commandHint());
        assertEquals("FuguLife", life.plugin());
        assertEquals("fugu.life.use", life.permission());
        assertFalse(life.keepOpen());
        assertFalse(life.defaultPinned());
        assertFalse(life.opOnly());
        assertTrue(
                HubCatalog.entriesIn("economy").stream()
                        .anyMatch(entry -> "life".equals(entry.id())),
                "life must be listed in economy");

        // HubGui.visible() hides plugin-backed entries when the backing plugin is absent;
        // matchesAnyPlugin is the same predicate it delegates to (see HubGui.visible).
        assertFalse(
                HubGui.matchesAnyPlugin(name -> false, life.plugin()),
                "life must be hidden when FuguLife is absent");
        assertFalse(
                HubGui.matchesAnyPlugin(name -> "OtherPlugin".equals(name), life.plugin()),
                "life must be hidden when only another plugin is enabled");
        assertTrue(
                HubGui.matchesAnyPlugin(name -> "FuguLife".equals(name), life.plugin()),
                "life must be visible when FuguLife is enabled");
    }

    @Test
    void fuguMapAndPartyEntriesMatchB242cContract() {
        HubCatalog.Entry map = HubCatalog.byId("fugu_map").orElseThrow();
        assertEquals("adventure", map.categoryId());
        assertEquals("FILLED_MAP", map.material());
        assertEquals("ITEM", map.iconKind());
        assertEquals("minecraft:filled_map", map.icon());
        assertEquals("全体マップ＆ナビ", map.title());
        assertEquals("ミニマップ・ピン・死亡回収", map.summary());
        assertEquals(
                "全体マップを開いて現在地・個人ピン・パーティピン・死亡位置・イベントへの案内を確認できます（Mキーでも開閉）",
                map.detail());
        assertEquals("まっぷ ちず map なび ぴん しぼう", map.keywords());
        assertEquals("map", map.command());
        assertEquals("/map", map.commandHint());
        assertEquals("FuguMap", map.plugin());
        assertEquals("fugumap.use", map.permission());
        assertFalse(map.keepOpen());
        assertFalse(map.defaultPinned());
        assertFalse(map.opOnly());

        HubCatalog.Entry party = HubCatalog.byId("fugu_party").orElseThrow();
        assertEquals("social", party.categoryId());
        assertEquals("PLAYER_HEAD", party.material());
        assertEquals("ITEM", party.iconKind());
        assertEquals("minecraft:player_head", party.icon());
        assertEquals("探索パーティ（8人）", party.title());
        assertEquals("最大8人で位置共有・一時ピン", party.summary());
        assertEquals(
                "最大8人の探索パーティを作成・招待して位置や一時ピンを共有できます（レイド用4人パーティとは別管理）",
                party.detail());
        assertEquals("ぱーてぃ party ぐループ なかま いちきょうゆう", party.keywords());
        assertEquals("party", party.command());
        assertEquals("/party", party.commandHint());
        assertEquals("FuguMap", party.plugin());
        assertEquals("fugumap.use", party.permission());
        assertTrue(party.keepOpen());
        assertFalse(party.defaultPinned());
        assertFalse(party.opOnly());
    }

    @Test
    void fuguTvEntryInSocialMatchesB234b2Contract() {
        HubCatalog.Entry tv = HubCatalog.byId("fugu_tv").orElseThrow();
        assertEquals("social", tv.categoryId());
        assertEquals("POLISHED_BLACKSTONE_SLAB", tv.material());
        assertEquals("ITEM", tv.iconKind());
        assertEquals("minecraft:polished_blackstone_slab", tv.icon());
        assertEquals("Fugu TV", tv.title());
        assertEquals("3 サイズのテレビ家具を購入・設置", tv.summary());
        assertEquals(
                "建築士トビから 1×1（5,000C）・3×2（15,000C）・4×3（30,000C）の TV 家具を購入し、設置・回収できます",
                tv.detail());
        assertEquals("てれび tv ふぃぎゅあ かぐ 5,000 15,000 30,000 そうち かいしゅう", tv.keywords());
        assertEquals("tv", tv.command());
        assertEquals("/tv", tv.commandHint());
        assertEquals("FuguTv", tv.plugin());
        assertEquals("fugu.tv.use", tv.permission());
        assertTrue(tv.keepOpen());
        assertFalse(tv.defaultPinned());
        assertFalse(tv.opOnly());
        assertTrue(
                HubCatalog.entriesIn("social").stream()
                        .anyMatch(entry -> "fugu_tv".equals(entry.id())),
                "fugu_tv must be listed in social");
        assertFalse(
                HubCatalog.HOME_RECOMMENDED.contains("fugu_tv"),
                "HOME_RECOMMENDED must not contain fugu_tv (B-234b-2)");
        assertFalse(
                HubGui.matchesAnyPlugin(name -> false, tv.plugin()),
                "fugu_tv must be hidden when FuguTv is absent");
        assertTrue(
                HubGui.matchesAnyPlugin(name -> "FuguTv".equals(name), tv.plugin()),
                "fugu_tv must be visible when FuguTv is enabled");
    }

    @Test
    void effectiveCommandMapsMinionsellToReadOnlyStatus() {
        HubCatalog.Entry minionsell = HubCatalog.byId("minionsell").orElseThrow();
        assertEquals("minionsell status", HubGuiListener.effectiveCommand(minionsell));
        HubCatalog.Entry bukka = HubCatalog.byId("bukka").orElseThrow();
        assertEquals("bukka", HubGuiListener.effectiveCommand(bukka));
        assertEquals("", HubGuiListener.effectiveCommand(null));
    }

    @Test
    void minionsellEntryMatchesB302ManagementContract() {
        HubCatalog.Entry minionsell = HubCatalog.byId("minionsell").orElseThrow();
        assertEquals("economy", minionsell.categoryId());
        assertEquals("HOPPER", minionsell.material());
        assertEquals("ITEM", minionsell.iconKind());
        assertEquals("ミニオン管理", minionsell.title());
        assertEquals("一覧・自動売却・受取・強化", minionsell.summary());
        assertEquals(
                "全職Lv10ごとに1体受取（最大10体・配置5体まで）。5分ごとの自動売却、受取・強化は /menu から",
                minionsell.detail());
        assertEquals("みにおん かんり うけとり きょうか ばいきゃく minionsell", minionsell.keywords());
        assertEquals("minionsell", minionsell.command());
        assertEquals("/minionsell", minionsell.commandHint());
        assertEquals("FuguMinionBridge", minionsell.plugin());
        assertEquals("fugu.minion.sell", minionsell.permission());
        assertTrue(minionsell.keepOpen());
        assertFalse(minionsell.defaultPinned());
        assertFalse(minionsell.opOnly());
        assertTrue(
                HubCatalog.entriesIn("economy").stream()
                        .anyMatch(entry -> "minionsell".equals(entry.id())),
                "minionsell must be listed in economy");
    }

    @Test
    void mainBranchEntriesKeepTheirContract() {
        HubCatalog.Entry shop = HubCatalog.byId("shop").orElseThrow();
        assertEquals("shop", shop.categoryId());
        assertEquals("ショップ", shop.title());
        assertEquals("トレーダー一覧・検索", shop.summary());
        assertEquals("shop", shop.command());
        assertEquals("FuguVillagerBridge", shop.plugin());
        assertEquals("fugu.villager.use", shop.permission());
        assertFalse(shop.keepOpen());
        assertTrue(shop.defaultPinned());
        assertTrue(HubCatalog.byId("op_price").isEmpty());

        HubCatalog.Entry kasegi = HubCatalog.byId("kasegi").orElseThrow();
        assertEquals("economy", kasegi.categoryId());
        assertEquals("BOOK", kasegi.material());
        assertEquals("稼ぎ方ガイド", kasegi.title());
        assertEquals("序盤〜上級の稼ぎ方・ルーティン", kasegi.summary());
        assertEquals("kasegi", kasegi.command());
        assertEquals("", kasegi.plugin());
        assertEquals("fugu.guide.use", kasegi.permission());
        assertFalse(kasegi.keepOpen());
        assertTrue(kasegi.defaultPinned());

        HubCatalog.Entry news = HubCatalog.byId("kabu_news").orElseThrow();
        assertEquals("economy", news.categoryId());
        assertEquals("PAPER", news.material());
        assertEquals("市場NEWS板", news.title());
        assertEquals("相場の動き・為替・配当", news.summary());
        assertEquals("kabu news", news.command());
        assertEquals("FuguMarket", news.plugin());
        assertEquals("fugu.market.use", news.permission());
        assertFalse(news.keepOpen());

        HubCatalog.Entry casino = HubCatalog.byId("casino").orElseThrow();
        assertEquals("casino", casino.categoryId());
        assertEquals("FIREWORK_ROCKET", casino.material());
        assertEquals("カジノラウンジ", casino.title());
        assertEquals("CRASH・ルーレット・BJ・スロット・JP", casino.summary());
        assertEquals("casino", casino.command());
        assertEquals("FuguGacha", casino.plugin());
        assertEquals("fugu.casino.use", casino.permission());
        assertFalse(casino.keepOpen());
        assertTrue(casino.defaultPinned());

        HubCatalog.Entry raid = HubCatalog.byId("raid").orElseThrow();
        assertEquals("adventure", raid.categoryId());
        assertEquals("LODESTONE", raid.material());
        assertEquals("レイド", raid.title());
        assertEquals("多階層ハクスラ脱出ダンジョン", raid.summary());
        assertEquals("raid", raid.command());
        assertEquals("FuguRaid", raid.plugin());
        assertEquals("fugu.raid.use", raid.permission());
        assertFalse(raid.keepOpen());

        HubCatalog.Entry craft = HubCatalog.byId("craftlevel").orElseThrow();
        assertEquals("gear", craft.categoryId());
        assertEquals("SMITHING_TABLE", craft.material());
        assertEquals("作業台レベル・付け直し", craft.title());
        assertEquals("メニュー内で付け直し・12種図鑑", craft.summary());
        assertTrue(craft.detail().contains("付け直し"));
        assertTrue(craft.detail().contains("12種"));
        assertEquals("craftlevel", craft.command());
        assertEquals("FuguCrafting", craft.plugin());
        assertEquals("", craft.permission());
        assertTrue(craft.keepOpen());
        assertTrue(craft.defaultPinned());

        // B-169 Pet Reborn opens its own Companion UI, so /menu closes instead of staying open.
        HubCatalog.Entry pet = HubCatalog.byId("pet").orElseThrow();
        assertEquals("pet", pet.command());
        assertFalse(pet.keepOpen());
        assertFalse(pet.defaultPinned());

        HubCatalog.Entry jukeboxUi = HubCatalog.byId("jukebox_ui").orElseThrow();
        assertEquals("social", jukeboxUi.categoryId());
        assertEquals("JUKEBOX", jukeboxUi.material());
        assertEquals("音楽ライブラリ・10バンドEQ・同期聴取", jukeboxUi.summary());
        assertEquals("jukebox ui", jukeboxUi.command());
        assertEquals("FuguJukebox", jukeboxUi.plugin());
        assertEquals("fugujukebox.use", jukeboxUi.permission());
        assertFalse(jukeboxUi.keepOpen());

        HubCatalog.Entry jukeboxSync = HubCatalog.byId("jukebox_sync").orElseThrow();
        assertEquals("social", jukeboxSync.categoryId());
        assertEquals("MUSIC_DISC_OTHERSIDE", jukeboxSync.material());
        assertEquals("同期聴取・周囲の音楽", jukeboxSync.title());
        assertEquals("他プレイヤーの曲を3D/2D同期再生", jukeboxSync.summary());
        assertEquals("jukebox ui sync", jukeboxSync.command());
        assertEquals("FuguJukebox", jukeboxSync.plugin());
        assertEquals("fugujukebox.use", jukeboxSync.permission());
        assertTrue(jukeboxSync.keepOpen());
        assertFalse(jukeboxSync.defaultPinned());
        assertFalse(jukeboxSync.opOnly());
    }

    @Test
    void mailboxAndHomeHighlightsMatchTheChestContract() {
        HubCatalog.Entry claim = HubCatalog.byId("fugu_claim").orElseThrow();
        HubCatalog.Entry list = HubCatalog.byId("fugu_mailbox").orElseThrow();
        assertEquals("PAPER", claim.material());
        assertEquals("PAPER", list.material());
        assertEquals("MAILBOX_STATE", claim.iconKind());
        assertEquals("MAILBOX_STATE", list.iconKind());
        assertTrue(claim.keepOpen());
        assertTrue(list.keepOpen());
        assertTrue(claim.defaultPinned());

        Set<String> pinned =
                HubCatalog.entries().stream()
                        .filter(HubCatalog.Entry::defaultPinned)
                        .map(HubCatalog.Entry::id)
                        .collect(Collectors.toSet());
        assertEquals(
                Set.of("loginreward", "fugu_claim", "shop", "bag", "kasegi", "casino", "craftlevel"),
                pinned);

        assertEquals(
                List.of(
                        "shop",
                        "loginreward",
                        "daily",
                        "bag",
                        "gacha",
                        "hunt",
                        "raid_start",
                        "jukebox_ui"),
                HubCatalog.HOME_RECOMMENDED);

        Set<String> expectedKeepOpen =
                Set.of(
                        "fugu_claim",
                        "fugu_mailbox",
                        "fugushop_list",
                        "villager_prices",
                        "auction",
                        "fugu_balance",
                        "bukka",
                        "tax",
                        "baltop",
                        "minionsell",
                        "progress",
                        "raid_status",
                        "rtp",
                        "mirror",
                        "difficulty",
                        "fishing",
                        "craftlevel",
                        "cooking",
                        "deathcoords",
                        "bottle_exp",
                        "slot_odds",
                        "jukebox_sync",
                        "fugu_party",
                        "fugu_tv",
                        "matome",
                        "coords_gui",
                        "media_status",
                        "hud",
                        "chatsound",
                        "op_core",
                        "op_hud_perf",
                        "op_ai",
                        "op_market",
                        "op_signshop",
                        "op_holdings",
                        "op_jobs",
                        "op_villager",
                        "op_bags",
                        "op_potions",
                        "op_enchant",
                        "op_rgbmob",
                        "op_casino",
                        "op_combat",
                        "op_rpg",
                        "op_raid",
                        "op_discord",
                        "op_jukebox",
                        "op_soundboard",
                        "op_media");
        assertEquals(49, expectedKeepOpen.size());
        Set<String> actualKeepOpen =
                HubCatalog.entries().stream()
                        .filter(HubCatalog.Entry::keepOpen)
                        .map(HubCatalog.Entry::id)
                        .collect(Collectors.toSet());
        assertEquals(expectedKeepOpen, actualKeepOpen);
    }

    @Test
    void newPlayerAndOpEntriesHaveUniqueIdsCorrectFlagsAndPermissions() {
        List<String> newPlayerIds =
                List.of(
                        "elite",
                        "slot_play",
                        "bottle_exp",
                        "gsit_sit",
                        "gsit_lay");
        assertEquals(5, new HashSet<>(newPlayerIds).size());
        for (String id : newPlayerIds) {
            HubCatalog.Entry entry = HubCatalog.byId(id).orElseThrow();
            assertFalse(entry.opOnly(), "player entry should not be opOnly: " + id);
            assertFalse("admin".equals(entry.categoryId()));
        }

        List<String> opIds =
                List.of(
                        "op_core",
                        "op_hud_perf",
                        "op_ai",
                        "op_market",
                        "op_signshop",
                        "op_holdings",
                        "op_jobs",
                        "op_villager",
                        "op_bags",
                        "op_potions",
                        "op_enchant",
                        "op_rgbmob",
                        "op_casino",
                        "op_combat",
                        "op_rpg",
                        "op_raid",
                        "op_discord",
                        "op_jukebox",
                        "op_soundboard",
                        "op_media");
        assertEquals(20, new HashSet<>(opIds).size());
        for (String id : opIds) {
            HubCatalog.Entry entry = HubCatalog.byId(id).orElseThrow();
            assertTrue(entry.opOnly(), "OP entry must be opOnly: " + id);
            assertEquals("admin", entry.categoryId(), "OP entry must be in admin: " + id);
            assertTrue(entry.keepOpen(), "OP entry must be keepOpen: " + id);
            assertFalse(entry.defaultPinned(), "OP entry must not be defaultPinned: " + id);
        }

        HubCatalog.Entry hud = HubCatalog.byId("hud").orElseThrow();
        assertFalse(hud.detail().contains("位置"));

        HubCatalog.Entry hudLayout = HubCatalog.byId("hud_layout").orElseThrow();
        assertEquals("settings", hudLayout.categoryId());
        assertEquals("HUD配置・デザイン", hudLayout.title());
        assertEquals("hud layout", hudLayout.command());
        assertEquals("FuguCore", hudLayout.plugin());
        assertEquals("fugu.hud.use", hudLayout.permission());
        assertFalse(hudLayout.keepOpen());
        assertEquals("レイド管理・状況", HubCatalog.byId("raid_status").orElseThrow().title());

        // Verify HubGui pipe-separated plugin and permission matching helpers.
        assertTrue(HubGui.matchesAnyPlugin("FuguCore"::equals, "FuguCore|FuguPlayerUx"));
        assertFalse(HubGui.matchesAnyPlugin("Other"::equals, "FuguCore|FuguPlayerUx"));
        assertTrue(HubGui.matchesPermission(true, true, p -> false, "OP_ONLY"));
        assertFalse(HubGui.matchesPermission(true, false, p -> true, "OP_ONLY"));
        assertTrue(HubGui.matchesPermission(true, false, "fugu.bag.audit"::equals, "fugu.bag.give|fugu.bag.audit"));
        assertFalse(HubGui.matchesPermission(true, false, p -> false, "fugu.bag.give|fugu.bag.audit"));
    }

    @Test
    void pluginYmlRegistersBukkaAndEverySoftDepend() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.contains("bukka:"));
        assertTrue(yml.contains("[prices]"));
        assertTrue(yml.contains("fugu.bukka.use"));
        assertTrue(yml.contains("権限がありません (fugu.bukka.use)"));
        assertTrue(!yml.contains("時給"));
        assertTrue(yml.contains("kasegi:"));
        assertTrue(yml.contains("fugu.guide.use"));
        assertTrue(yml.contains("[hub, fmenu, cmds, commandhub]"));
        String softBlock =
                yml.replace("\r\n", "\n")
                        .substring(yml.replace("\r\n", "\n").indexOf("softdepend:\n"))
                        .split("\ncommands:")[0];
        Set<String> softDepends =
                softBlock.lines()
                        .map(String::trim)
                        .filter(line -> line.startsWith("- "))
                        .map(line -> line.substring(2).trim())
                        .collect(Collectors.toSet());
        assertEquals(32, softDepends.size(), "softdepend list changed: " + softDepends);
        // B-142 regression guard: abolished legacy shop plugin/commands must never reappear.
        String legacyShopPlugin = "Fugu" + "Server" + "Shop";
        String legacyShopCmd = "server" + "shop";
        String legacyShopSearchId = "shop" + "_search";
        assertFalse(softDepends.contains(legacyShopPlugin), "abolished shop plugin in softdepend");
        assertFalse(yml.contains(legacyShopPlugin), "abolished shop plugin in plugin.yml");
        for (HubCatalog.Entry entry : HubCatalog.entries()) {
            assertTrue(
                    entry.plugin().isEmpty() || softDepends.contains(entry.plugin()),
                    entry.id() + " uses plugin outside softdepend: " + entry.plugin());
            assertFalse(
                    legacyShopPlugin.equalsIgnoreCase(entry.plugin()),
                    entry.id() + " references abolished shop plugin");
            assertFalse(
                    legacyShopSearchId.equals(entry.id()),
                    "abolished search entry reappeared: " + entry.id());
            assertFalse(
                    entry.command().toLowerCase(java.util.Locale.ROOT).contains(legacyShopCmd),
                    entry.id() + " references abolished shop command");
        }
        for (String plugin :
                new String[] {
                    "FuguCore",
                    "FuguGacha",
                    "FuguRpg",
                    "FuguPlayerUx",
                    "FuguBags",
                    "FuguVillagerBridge",
                    "FuguDiscordHub",
                    "FuguSignShop",
                    "FuguTrade",
                    "FuguAuction",
                    "FuguCrafting",
                    "FuguSoundboard",
                    "FuguJobsBridge",
                    "FuguMarket",
                    "FuguRaid",
                    "FuguJukebox",
                    "FuguFishing",
                    "FuguCombat",
                    "FuguMinionBridge",
                    "FuguMediaBridge",
                    "FuguHoldings",
                    "FuguProposalBridge",
                    "FuguPotions",
                    "FuguEnchantBridge",
                    "FuguMobBridge",
                    "BottledExp",
                    "GSit",
                    "Jobs",
                    "FuguCooking",
                    "FuguMap",
                    "FuguLife",
                    "FuguTv"
                }) {
            assertTrue(yml.contains("- " + plugin), "missing softdepend " + plugin);
        }
    }
}
