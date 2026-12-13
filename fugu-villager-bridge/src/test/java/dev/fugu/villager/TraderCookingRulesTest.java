package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderCookingRulesTest {
    // Mirrors FuguCooking UtensilType (B-185 v2): id -> fixed list price in coins.
    private static final Map<String, Long> UTENSIL_PRICES =
            Map.of(
                    "iron_skillet", 500L,
                    "cutting_board", 500L,
                    "stone_oven", 800L,
                    "cafe_counter", 400L,
                    "smoker_hearth", 600L);

    private static final Map<String, String> UTENSIL_NAMES =
            Map.of(
                    "iron_skillet", "鉄フライパン",
                    "cutting_board", "檜まな板＆包丁台",
                    "stone_oven", "レンガ石窯オーブン",
                    "cafe_counter", "喫茶・スイーツ台",
                    "smoker_hearth", "囲炉裏・燻製器");

    @TempDir Path temp;

    @Test
    void hiddenWhenDisabledOrServiceMissingOrEmpty() {
        assertFalse(TraderCookingRules.showCooking(false, true, 5));
        assertFalse(TraderCookingRules.showCooking(true, false, 5));
        assertFalse(TraderCookingRules.showCooking(true, true, 0));
        assertTrue(TraderCookingRules.showCooking(true, true, 5));
    }

    @Test
    void fixedPriceNeverDiscountsEvenAtTier4WithMaxHaggle() {
        int[] tierDiscountsBps = {0, 200, 400, 600, 800};
        int[] haggleDiscountsBps = {0, 500, TraderHaggleRules.HARD_MAX_DISCOUNT_BPS};
        for (Map.Entry<String, Long> utensil : UTENSIL_PRICES.entrySet()) {
            long expectedMinor = utensil.getValue() * 100L;
            for (int tierBps : tierDiscountsBps) {
                for (int haggleBps : haggleDiscountsBps) {
                    // fixedBuyMinor has no discount input by design: tier 4 + max haggle
                    // still returns exactly 100% list price (0% tier, 0% haggle).
                    assertEquals(
                            expectedMinor,
                            TraderCookingRules.fixedBuyMinor(utensil.getValue(), 2),
                            () -> utensil.getKey() + " tierBps=" + tierBps + " haggleBps=" + haggleBps);
                }
            }
            // Contrast: a potion-style tier discount WOULD undercut the list price, which is
            // exactly what the cooking rules must never do.
            assertTrue(
                    TraderPotionRules.discountedBuyMinor(utensil.getValue(), 2, 800)
                            < expectedMinor);
        }
        assertEquals(50_000L, TraderCookingRules.fixedBuyMinor(500L, 2));
        assertEquals(80_000L, TraderCookingRules.fixedBuyMinor(800L, 2));
        assertEquals(500L, TraderCookingRules.fixedBuyMinor(500L, 0));
        assertEquals(0L, TraderCookingRules.fixedBuyMinor(0L, 2));
        assertEquals(0L, TraderCookingRules.fixedBuyMinor(-5L, 2));
        assertEquals(0L, TraderCookingRules.fixedBuyMinor(500L, -1));
        assertEquals(0L, TraderCookingRules.fixedBuyMinor(Long.MAX_VALUE, 2));
    }

    @Test
    void buyOnlyRefusesResaleCompletely() {
        assertFalse(TraderCookingRules.allowsSell());
        assertEquals(0L, TraderCookingRules.sellMinor());
        assertTrue(TraderCookingRules.refusesSell(true));
        assertFalse(TraderCookingRules.refusesSell(false));
        assertTrue(TraderCookingRules.priceMatches(50_000L, 50_000L));
        assertFalse(TraderCookingRules.priceMatches(50_000L, 46_000L));
        assertEquals("FUGU_COOKING:iron_skillet", TraderCookingRules.itemKey(" IRON_SKILLET "));
        assertEquals("FUGU_COOKING:", TraderCookingRules.itemKey(null));
    }

    @Test
    void blackmarketAppraisalRejectsCookingEquipmentEvenWithOraclePrice() {
        TraderSellService.SlotAppraisal blocked =
                TraderSellService.appraiseBlackmarketNonBag(
                        (PersistentDataContainerView) null,
                        Material.PAPER,
                        false,
                        true,
                        false,
                        false,
                        50_000L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2,
                        false,
                        0,
                        0,
                        0L,
                        true);
        assertFalse(blocked.sellable());
        assertEquals(0L, blocked.unitSellMinor());

        // Control: the identical appraisal without the cooking flag is sellable, so the
        // rejection above comes from the cooking double-block, not the oracle price.
        TraderSellService.SlotAppraisal control =
                TraderSellService.appraiseBlackmarketNonBag(
                        (PersistentDataContainerView) null,
                        Material.PAPER,
                        false,
                        true,
                        false,
                        false,
                        50_000L,
                        8_000,
                        new int[0],
                        45,
                        2000,
                        2,
                        false,
                        0,
                        0,
                        0L,
                        false);
        assertTrue(control.sellable());
        assertTrue(control.unitSellMinor() > 0L);
    }

    @Test
    void searchHitsMaronFoodShelfByUtensilKeywords() throws Exception {
        List<TraderDefinition> traders = loadTraders();
        Map<String, String> queries =
                Map.of(
                        "フライパン", "iron_skillet",
                        "まな板", "cutting_board",
                        "石窯", "stone_oven",
                        "喫茶", "cafe_counter",
                        "燻製", "smoker_hearth");
        for (Map.Entry<String, String> query : queries.entrySet()) {
            List<TraderSearch.Result> hits =
                    TraderSearch.search(
                            traders,
                            List.of(),
                            s -> s,
                            List.copyOf(UTENSIL_PRICES.keySet()),
                            UTENSIL_NAMES::get,
                            query.getKey());
            assertTrue(
                    hits.stream()
                            .anyMatch(
                                    r ->
                                            r.isCooking()
                                                    && "food".equals(r.trader().id())
                                                    && query.getValue().equals(r.cookingUtensilId())),
                    () -> "no cooking hit for " + query.getKey() + ": " + hits);
        }

        // Legacy 4-arg overload keeps working and never fabricates cooking results.
        List<TraderSearch.Result> legacy =
                TraderSearch.search(traders, List.of("amplify"), s -> s, "フライパン");
        assertTrue(legacy.stream().noneMatch(TraderSearch.Result::isCooking));
    }

    @Test
    void maronPersonalityGuidesPlayersToCookingUtensils() {
        TraderPersonality maron = TraderPersonality.forTrader("food", "マロン", "食料品");
        assertTrue(maron.favoriteTopics().contains("フライパン"));
        assertTrue(maron.favoriteTopics().contains("石窯"));
        assertTrue(maron.favoriteTopics().contains("燻製"));
        assertTrue(maron.background().contains("/cook"));
        assertTrue(maron.background().contains("定価で揃う"));
        assertTrue(
                maron.sampleDialogues().stream()
                        .anyMatch(s -> s.traderReply().contains("フライパン・石窯・燻製器")));
        assertTrue(
                maron.quickPrompts().stream().anyMatch(p -> p.contains("フライパン")));
    }

    @Test
    void companionCookingBreakdownShowsFixedPriceWithoutDiscountPercent() {
        String breakdown = ShopCompanionBridge.cookingBuyBreakdown("500.00");
        assertTrue(breakdown.contains("定価固定"));
        assertTrue(breakdown.contains("割引なし"));
        assertFalse(breakdown.contains("%"));
        assertEquals("PAPER", ShopCompanionBridge.cookingBuyMaterialName(null, null));
        assertEquals("CAMPFIRE", ShopCompanionBridge.cookingBuyMaterialName(null, "CAMPFIRE"));
        assertEquals("PAPER", ShopCompanionBridge.cookingBuyMaterialName("PAPER", "CAMPFIRE"));
    }

    @Test
    void legacyTraderDefinitionConstructorsDefaultCookingOff() {
        TraderDefinition legacy11 =
                new TraderDefinition(
                        "general", "ポッケ", "旅商人", "LEATHERWORKER", "PLAINS", "general",
                        1.2, false, List.of(), List.of(), List.of());
        assertFalse(legacy11.includeFuguPotions());
        assertFalse(legacy11.includeFuguCooking());

        TraderDefinition legacy12 =
                new TraderDefinition(
                        "potion", "リラ", "薬屋", "CLERIC", "SWAMP", "potion",
                        1.3, false, true, List.of(), List.of(), List.of());
        assertTrue(legacy12.includeFuguPotions());
        assertFalse(legacy12.includeFuguCooking());
    }

    private List<TraderDefinition> loadTraders() throws Exception {
        Path file = temp.resolve("traders.yml");
        try (InputStream in = getClass().getResourceAsStream("/traders.yml")) {
            assertTrue(in != null, "traders.yml resource");
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection root = yaml.getConfigurationSection("traders");
        assertTrue(root != null);
        return TraderCatalog.parse(
                root,
                TraderProgression.parse(yaml.getConfigurationSection("progression")),
                null,
                Logger.getLogger("TraderCookingRulesTest"));
    }
}
