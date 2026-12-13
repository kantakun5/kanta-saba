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
    void cookingCardsReflectB185V2WithoutLegacyReward() {
        // Legacy v1 reward must never be advertised (split literal avoids a false grep hit).
        String legacyReward = "34" + "," + "000";

        Card mid =
                EarningGuideCatalog.cardsFor(Tab.MID).stream()
                        .filter(c -> "cook".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("CAMPFIRE", mid.material());
        assertEquals("バフ飯＆大皿団らんで作業効率UP", mid.title());
        assertEquals("FuguCooking", mid.plugin());
        String midLines = String.join(" ", mid.lines());
        assertTrue(midLines.contains("40種"));
        assertTrue(midLines.contains("6大調理器具"));
        assertTrue(midLines.contains("2人以上"));
        assertTrue(midLines.contains("バフ飯"));

        Card daily =
                EarningGuideCatalog.cardsFor(Tab.DAILY).stream()
                        .filter(c -> "cook".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("COOKED_BEEF", daily.material());
        assertEquals("STEP 7：本日のまかない＆シェフ手帳", daily.title());
        assertEquals("FuguCooking", daily.plugin());
        String dailyLines = String.join(" ", daily.lines());
        assertTrue(dailyLines.contains("02:00"));
        assertTrue(dailyLines.contains("料理XP 2倍"));
        assertTrue(dailyLines.contains("シェフ手帳4軸"));
        assertTrue(dailyLines.contains("称号＆調味料"));

        Card spend =
                EarningGuideCatalog.cardsFor(Tab.SPEND).stream()
                        .filter(c -> "cook shop".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals("IRON_SHOVEL", spend.material());
        assertEquals("グルメ料理の器具＆調味料＆AI創作", spend.title());
        assertEquals("FuguCooking", spend.plugin());
        String spendLines = String.join(" ", spend.lines());
        assertTrue(spendLines.contains("設置型5器具"));
        assertTrue(spendLines.contains("400〜800C"));
        assertTrue(spendLines.contains("調味料3種"));
        assertTrue(spendLines.contains("100〜500C"));
        assertTrue(spendLines.contains("30回"));
        assertTrue(spendLines.contains("100C/回"));

        for (Tab tab : Tab.values()) {
            for (Card card : EarningGuideCatalog.cardsFor(tab)) {
                String joined = card.title() + " " + String.join(" ", card.lines());
                assertFalse(joined.contains(legacyReward), "legacy reward leaked: " + card.title());
            }
        }
    }

    @Test
    void spendCardsStayInInnerColumnsWithoutDuplicates() {
        // B-240 A2 P2-6: the cooking card used to sit on the right-edge column (slot 35,
        // col 8) while every other card uses inner columns 1-7 (slot % 9).
        List<Card> spend = EarningGuideCatalog.cardsFor(Tab.SPEND);
        assertFalse(spend.isEmpty());
        Set<Integer> slots = new HashSet<>();
        for (Card card : spend) {
            int col = card.slot() % 9;
            assertTrue(
                    col >= 1 && col <= 7,
                    "SPEND card outside inner columns 1-7: slot="
                            + card.slot()
                            + " ("
                            + card.title()
                            + ")");
            assertTrue(slots.add(card.slot()), "duplicate SPEND card slot: " + card.slot());
        }
        Card cooking =
                spend.stream()
                        .filter(c -> "cook shop".equals(c.command()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(37, cooking.slot());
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
