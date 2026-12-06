package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.hub.EarningGuideCatalog.Card;
import dev.fugu.hub.EarningGuideCatalog.Tab;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class EarningGuideCatalogTest {
    @Test
    void allTabsHaveUniqueNavSlotsValidMaterialsAndNonOverlappingCards() {
        Set<Integer> navSlots = new HashSet<>();
        for (Tab tab : Tab.values()) {
            assertTrue(tab.navSlot() >= 1 && tab.navSlot() <= 8, "navSlot " + tab);
            assertTrue(navSlots.add(tab.navSlot()), "duplicate navSlot " + tab);
            assertNotNull(Material.valueOf(tab.iconMaterial()));
            assertFalse(tab.label().isBlank());
            assertFalse(tab.subtitle().isBlank());

            List<Card> cards = EarningGuideCatalog.cardsFor(tab);
            assertTrue(cards.size() >= 6, "expected >=6 cards for " + tab);
            Set<Integer> cardSlots = new HashSet<>();
            for (Card card : cards) {
                assertTrue(card.slot() >= 9 && card.slot() <= 44, "card slot out of body: " + card.slot());
                assertTrue(cardSlots.add(card.slot()), "duplicate card slot in " + tab + ": " + card.slot());
                assertNotNull(Material.valueOf(card.material()), "bad material " + card.material());
                assertFalse(card.title().isBlank());
                assertFalse(card.lines().isEmpty());
                String joined = card.title() + " " + String.join(" ", card.lines());
                assertFalse(joined.contains("-10%"), "no haggle max spoiler: " + card.title());
                assertFalse(joined.contains("3D回転"), "no 3D drag spoiler: " + card.title());
                assertFalse(joined.contains("ドラッグ"), "no drag spoiler: " + card.title());
                assertFalse(joined.toLowerCase().contains("sarashina"), "no internal model name: " + card.title());
            }
        }
    }

    @Test
    void tabParserHandlesAliasesAndDefaultsToBeginner() {
        assertEquals(Tab.BEGINNER, Tab.parse(null));
        assertEquals(Tab.BEGINNER, Tab.parse(""));
        assertEquals(Tab.BEGINNER, Tab.parse("unknown"));
        assertEquals(Tab.MID, Tab.parse("mid"));
        assertEquals(Tab.MID, Tab.parse("中盤"));
        assertEquals(Tab.ENDGAME, Tab.parse("endgame"));
        assertEquals(Tab.ENDGAME, Tab.parse("上級"));
        assertEquals(Tab.DAILY, Tab.parse("daily"));
        assertEquals(Tab.DAILY, Tab.parse("ルーティン"));
        assertEquals(Tab.SPEND, Tab.parse("spend"));
        assertEquals(Tab.SPEND, Tab.parse("使い道"));
    }

    @Test
    void guideReflectsLatestCasinoCraftBoardAuctionAndSignShopCommands() {
        List<Card> endgame = EarningGuideCatalog.cardsFor(Tab.ENDGAME);
        assertTrue(endgame.stream().anyMatch(c -> "casino".equals(c.command())));
        assertTrue(endgame.stream().anyMatch(c -> String.join(" ", c.lines()).contains("付加効果")));
        List<Card> mid = EarningGuideCatalog.cardsFor(Tab.MID);
        assertTrue(mid.stream().anyMatch(c -> "fugushop gui".equals(c.command())));
        assertTrue(mid.stream().anyMatch(c -> String.join(" ", c.lines()).contains("/auction post")));
        List<Card> spend = EarningGuideCatalog.cardsFor(Tab.SPEND);
        assertTrue(spend.stream().anyMatch(c -> "craftlevel".equals(c.command())));
        assertTrue(spend.stream().anyMatch(c -> String.join(" ", c.lines()).contains("/kabu board")));
        assertTrue(spend.stream().anyMatch(c -> String.join(" ", c.lines()).contains("/gacha open10")));
    }

    @Test
    void pluginYmlRegistersKasegiCommandWithoutForbiddenKeywords() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.contains("kasegi:"));
        assertTrue(yml.contains("[guide, earn, moneyguide]"));
        assertTrue(yml.contains("fugu.guide.use"));
        assertFalse(yml.contains("時給"));
    }
}
