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
    void eightyEntriesAreCompleteAndCorrectlyCategorised() {
        List<HubCatalog.Entry> entries = HubCatalog.entries();
        assertEquals(80, entries.size());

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
            assertTrue(entry.summary().length() <= 22, "summary too long: " + entry.id());
            assertTrue(entry.detail().length() <= 56, "detail too long: " + entry.id());
            assertTrue(entry.commandHint().startsWith("/"), "commandHint " + entry.id());
            if (entry.opOnly()) {
                assertEquals("admin", entry.categoryId(), "opOnly must belong to admin: " + entry.id());
            } else {
                assertFalse("admin".equals(entry.categoryId()), "admin entry must be opOnly: " + entry.id());
            }
        }

        assertEquals(6, HubCatalog.entriesIn("rewards").size());
        assertEquals(7, HubCatalog.entriesIn("shop").size());
        assertEquals(7, HubCatalog.entriesIn("economy").size());
        assertEquals(9, HubCatalog.entriesIn("combat").size());
        assertEquals(7, HubCatalog.entriesIn("adventure").size());
        assertEquals(8, HubCatalog.entriesIn("gear").size());
        assertEquals(5, HubCatalog.entriesIn("casino").size());
        assertEquals(7, HubCatalog.entriesIn("social").size());
        assertEquals(3, HubCatalog.entriesIn("settings").size());
        assertEquals(21, HubCatalog.entriesIn("admin").size());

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
                    "fugushop browse",
                    "fuguvillager prices",
                    "trade",
                    "auction",
                    "fugu balance",
                    "kabu",
                    "bukka",
                    "tax",
                    "baltop",
                    "minionsell",
                    "jobs browse",
                    "jobskill",
                    "class",
                    "loadout",
                    "skillforge",
                    "passives",
                    "runes",
                    "progress",
                    "hunt",
                    "raid start",
                    "raid join",
                    "raid status",
                    "rtp",
                    "mirror",
                    "difficulty",
                    "bag",
                    "craftlevel",
                    "deathkeep",
                    "deathkeep upgrade",
                    "deathcoords",
                    "pet",
                    "pet upgrade",
                    "gacha",
                    "blackjack",
                    "coinflip",
                    "slot odds",
                    "jukebox ui",
                    "soundboard",
                    "matome",
                    "coords gui",
                    "media status",
                    "hud",
                    "chatsound",
                    "fugu packs"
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

        HubCatalog.Entry packs = HubCatalog.byId("fugu_packs").orElseThrow();
        assertEquals("リソースパック状態確認", packs.summary());
        assertEquals("配布中パックの状態を確認（再適用は /fugu packs apply）", packs.detail());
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
        assertEquals(Set.of("loginreward", "fugu_claim", "shop", "bag"), pinned);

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
                        "fugushop_browse",
                        "villager_prices",
                        "auction",
                        "shop_search",
                        "fugu_balance",
                        "fugu_pay",
                        "bukka",
                        "tax",
                        "baltop",
                        "minionsell",
                        "progress",
                        "raid_status",
                        "rtp",
                        "mirror",
                        "difficulty",
                        "craftlevel",
                        "deathcoords",
                        "pet",
                        "bottle_exp",
                        "slot_odds",
                        "slot_play",
                        "matome",
                        "coords_gui",
                        "media_status",
                        "hud",
                        "chatsound",
                        "fugu_packs",
                        "op_core",
                        "op_hud_perf",
                        "op_ai",
                        "op_price",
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
        assertEquals(51, expectedKeepOpen.size());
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
                        "fugu_pay",
                        "shop_search",
                        "elite",
                        "slot_play",
                        "bottle_exp",
                        "gsit_sit",
                        "gsit_lay");
        assertEquals(7, new HashSet<>(newPlayerIds).size());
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
                        "op_price",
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
        assertEquals(21, new HashSet<>(opIds).size());
        for (String id : opIds) {
            HubCatalog.Entry entry = HubCatalog.byId(id).orElseThrow();
            assertTrue(entry.opOnly(), "OP entry must be opOnly: " + id);
            assertEquals("admin", entry.categoryId(), "OP entry must be in admin: " + id);
            assertTrue(entry.keepOpen(), "OP entry must be keepOpen: " + id);
            assertFalse(entry.defaultPinned(), "OP entry must not be defaultPinned: " + id);
        }

        HubCatalog.Entry hud = HubCatalog.byId("hud").orElseThrow();
        assertFalse(hud.detail().contains("位置"));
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
        for (String plugin :
                new String[] {
                    "FuguCore",
                    "FuguGacha",
                    "FuguRpg",
                    "FuguServerShop",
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
                    "Jobs"
                }) {
            assertTrue(yml.contains("- " + plugin), "missing softdepend " + plugin);
        }
    }
}
