package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class HubCatalogTest {
    @Test
    void slotsAreUniqueAndInChest() {
        Set<Integer> slots = new HashSet<>();
        for (HubCatalog.Entry entry : HubCatalog.entries()) {
            assertTrue(entry.slot() >= 0 && entry.slot() < 54, "slot " + entry.slot());
            assertTrue(slots.add(entry.slot()), "duplicate slot " + entry.slot());
        }
    }

    @Test
    void coversEssentialPlayerCommands() {
        Set<String> commands =
                HubCatalog.entries().stream()
                        .map(HubCatalog.Entry::command)
                        .collect(Collectors.toSet());
        for (String need :
                new String[] {
                    "fugu balance",
                    "fugu claim",
                    "loginreward",
                    "daily",
                    "shop",
                    "gacha",
                    "jobs browse",
                    "jobskill",
                    "runes",
                    "hunt",
                    "coords gui",
                    "fugushop list",
                    "difficulty",
                    "rtp",
                    "blackjack",
                    "trade",
                    "auction",
                    "tax",
                    "bukka",
                    "craftlevel",
                    "soundboard",
                    "combat",
                    "raid",
                    "kabu news",
                    "kasegi",
                    "casino"
                }) {
            assertTrue(commands.contains(need), "missing " + need);
        }
        assertEquals(44, HubCatalog.entries().size());
        HubCatalog.Entry casino =
                HubCatalog.entries().stream()
                        .filter(e -> "casino".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(52, casino.slot());
        assertEquals("FIREWORK_ROCKET", casino.material());
        assertEquals("カジノラウンジ", casino.title());
        assertEquals("FuguGacha", casino.plugin());
        assertEquals("fugu.casino.use", casino.permission());
        HubCatalog.Entry guide =
                HubCatalog.entries().stream()
                        .filter(e -> "kasegi".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(6, guide.slot());
        assertEquals("BOOK", guide.material());
        assertEquals("稼ぎ方ガイド", guide.title());
        assertEquals("fugu.guide.use", guide.permission());
        HubCatalog.Entry shop =
                HubCatalog.entries().stream()
                        .filter(e -> "shop".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(19, shop.slot());
        assertEquals("FuguVillagerBridge", shop.plugin());
        assertEquals("fugu.villager.use", shop.permission());
        assertEquals("ショップ", shop.title());
        HubCatalog.Entry combat =
                HubCatalog.entries().stream()
                        .filter(e -> "combat".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(27, combat.slot());
        assertEquals("FuguCombat", combat.plugin());
        assertEquals("fugu.combat.use", combat.permission());
        assertEquals("戦闘", combat.title());
        HubCatalog.Entry tax =
                HubCatalog.entries().stream()
                        .filter(e -> "tax".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(32, tax.slot());
        assertEquals("FuguJobsBridge", tax.plugin());
        assertEquals("fugu.tax.use", tax.permission());
        HubCatalog.Entry bukka =
                HubCatalog.entries().stream()
                        .filter(e -> "bukka".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(33, bukka.slot());
        assertEquals("BREAD", bukka.material());
        assertEquals("物価", bukka.title());
        assertEquals("5品の今の値段", bukka.lore());
        assertEquals("", bukka.plugin());
        assertEquals("fugu.bukka.use", bukka.permission());

        HubCatalog.Entry craft =
                HubCatalog.entries().stream()
                        .filter(e -> "craftlevel".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(35, craft.slot());
        assertEquals("FuguCrafting", craft.plugin());
        assertEquals("SMITHING_TABLE", craft.material());

        HubCatalog.Entry soundboard =
                HubCatalog.entries().stream()
                        .filter(e -> "soundboard".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(46, soundboard.slot());
        assertEquals("FuguSoundboard", soundboard.plugin());
        assertEquals("GOAT_HORN", soundboard.material());

        HubCatalog.Entry raid =
                HubCatalog.entries().stream()
                        .filter(e -> "raid".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(50, raid.slot());
        assertEquals("LODESTONE", raid.material());
        assertEquals("レイド", raid.title());
        assertEquals("FuguRaid", raid.plugin());
        assertEquals("fugu.raid.use", raid.permission());

        HubCatalog.Entry marketNews =
                HubCatalog.entries().stream()
                        .filter(e -> "kabu news".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(51, marketNews.slot());
        assertEquals("PAPER", marketNews.material());
        assertEquals("市場NEWS板", marketNews.title());
        assertEquals("FuguMarket", marketNews.plugin());
        assertEquals("fugu.market.use", marketNews.permission());
    }

    @Test
    void contentEntriesUseColumnsOneToEight() {
        for (HubCatalog.Entry entry : HubCatalog.entries()) {
            if ("close".equals(entry.command())) {
                assertEquals(53, entry.slot());
                continue;
            }
            if (entry.slot() == 0 || (entry.slot() == 27 && "combat".equals(entry.command()))) {
                continue; // root icon or Row 3 combat hub entry
            }
            assertTrue(
                    entry.slot() % 9 >= 1 && entry.slot() % 9 <= 8,
                    "slot " + entry.slot() + " is in column 0: " + entry.command());
        }
    }

    @Test
    void mailboxButtonsUsePaperForResourcePack() {
        HubCatalog.Entry claim =
                HubCatalog.entries().stream()
                        .filter(e -> "fugu claim".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        HubCatalog.Entry list =
                HubCatalog.entries().stream()
                        .filter(e -> "fugu mailbox".equals(e.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("PAPER", claim.material());
        assertEquals("PAPER", list.material());
        assertEquals(2, claim.slot());
        assertEquals(3, list.slot());
    }

    @Test
    void pluginYmlRegistersBukka() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.contains("bukka:"));
        assertTrue(yml.contains("[prices]"));
        assertTrue(yml.contains("fugu.bukka.use"));
        assertTrue(yml.contains("権限がありません (fugu.bukka.use)"));
        assertTrue(!yml.contains("時給"));
        assertTrue(yml.contains("FuguCrafting"));
        assertTrue(yml.contains("FuguSoundboard"));
        assertTrue(yml.contains("FuguJobsBridge"));
        assertTrue(yml.contains("FuguMarket"));
        assertTrue(yml.contains("FuguVillagerBridge"));
        assertTrue(yml.contains("FuguRaid"));
        assertTrue(!yml.contains("FuguServerShop"));
    }
}
