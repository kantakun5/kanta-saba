package dev.fugu.cooking.companion;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.DailyCookingRequest;
import dev.fugu.cooking.db.CookingDatabase;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-262 Companion snapshot contract: seed items, dailyRequest, guide, ingredientSources. */
class B262BridgeContractTest {
    @TempDir
    Path temp;

    private static Player fakePlayer(UUID uuid) {
        PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(
                B262BridgeContractTest.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                (proxy, method, args) -> null);
        return (Player) Proxy.newProxyInstance(
                B262BridgeContractTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getInventory" -> inventory;
                    case "getName" -> "Tester";
                    case "isOnline" -> true;
                    default -> null;
                });
    }

    private static CookingConfig openGateConfig() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("shop.require-food-trader-unlock", false);
        return CookingConfig.fromConfig(yaml);
    }

    @Test
    void seedShopItemLockedAndUnlockedShapes() {
        Map<String, Object> locked = CookingCompanionBridge.seedShopItem(
                CropType.RICE, CookingConfig.defaults(), false, 7L);
        assertEquals("seed:rice", locked.get("sku"));
        assertEquals("seed", locked.get("kind"));
        assertEquals("稲の種", locked.get("name"));
        assertEquals(100L, locked.get("priceCoins"));
        assertEquals(10_000L, locked.get("priceMinor"));
        assertEquals("WHEAT_SEEDS", locked.get("materialId"));
        assertEquals("seed_rice", locked.get("modelId"));
        assertEquals(Boolean.TRUE, locked.get("lockedByTrader"));
        assertEquals(Boolean.FALSE, locked.get("unlocked"));
        assertEquals(Boolean.FALSE, locked.get("equipment"));
        assertEquals("", locked.get("itemKey"));
        assertEquals(0L, locked.get("ownedPlacedCount"));
        assertEquals(0L, locked.get("maxPlacedCount"));
        assertEquals("TRADER_LOCKED", locked.get("lockedReason"));
        assertTrue(((String) locked.get("traderLocationHint")).contains("マロン"));
        String description = (String) locked.get("description");
        assertTrue(description.contains("稲"), description);
        assertTrue(description.contains("100C"), description);
        assertTrue(description.contains("マロン"), description);
        assertEquals(7L, locked.get("viewEpoch"));

        Map<String, Object> unlocked = CookingCompanionBridge.seedShopItem(
                CropType.GARLIC, CookingConfig.defaults(), true, 9L);
        assertEquals("seed:garlic", unlocked.get("sku"));
        assertEquals("seed_garlic", unlocked.get("modelId"));
        assertEquals(Boolean.FALSE, unlocked.get("lockedByTrader"));
        assertEquals(Boolean.TRUE, unlocked.get("unlocked"));
        assertEquals("", unlocked.get("traderLocationHint"));
        assertEquals("", unlocked.get("lockedReason"));
    }

    @Test
    void dailyRequestSectionCarriesCountsRewardAndStatusText() {
        DailyCookingRequest request = DailyCookingRequest.forDayKey("2026-12-19", CookingConfig.defaults());

        Map<String, Object> shortByOne = CookingCompanionBridge.dailyRequestSection(request, 2, false);
        assertEquals("2026-12-19", shortByOne.get("dayKey"));
        assertEquals(request.ingredientId(), shortByOne.get("ingredientId"));
        assertEquals(request.ingredientName(), shortByOne.get("ingredientName"));
        assertEquals(3L, shortByOne.get("requiredCount"));
        assertEquals(2L, shortByOne.get("heldCount"));
        assertEquals(Boolean.FALSE, shortByOne.get("completed"));
        assertEquals(250L, shortByOne.get("rewardCoins"));
        assertEquals(1L, shortByOne.get("rewardSeedCount"));
        assertEquals("ing_" + request.ingredientId(), shortByOne.get("modelId"));
        assertFalse(((String) shortByOne.get("sourceText")).isBlank());
        assertEquals("あと1個", shortByOne.get("statusText"));

        assertEquals("納品できます",
                CookingCompanionBridge.dailyRequestSection(request, 3, false).get("statusText"));
        Map<String, Object> completed = CookingCompanionBridge.dailyRequestSection(request, 0, true);
        assertEquals(Boolean.TRUE, completed.get("completed"));
        assertEquals("本日完了", completed.get("statusText"));

        // JSON round-trip through the wire codec's parser keeps the contract intact.
        Map<String, Object> parsed = MiniJson.parseObject(MiniJson.stringify(shortByOne));
        assertEquals("2026-12-19", parsed.get("dayKey"));
        assertEquals(250L, MiniJson.getLong(parsed, "rewardCoins", 0L));
    }

    @Test
    void guideSectionHas48EntriesWithCropAndIngredientShapes() {
        Map<String, Object> guide = CookingCompanionBridge.guideSection();
        assertEquals(48L, guide.get("count"));
        @SuppressWarnings("unchecked")
        List<Object> entries = (List<Object>) guide.get("entries");
        assertEquals(48, entries.size());

        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) entries.get(0);
        assertEquals("crop", first.get("kind"));
        assertEquals("rice", first.get("id"));
        assertEquals("稲の種", first.get("name"));
        assertEquals("seed_rice", first.get("modelId"));
        assertEquals("WHEAT_SEEDS", first.get("materialId"));
        assertTrue(((String) first.get("sourceText")).contains("100C"));

        @SuppressWarnings("unchecked")
        Map<String, Object> twelfth = (Map<String, Object>) entries.get(12);
        assertEquals("ingredient", twelfth.get("kind"));
        assertEquals("wagyu_sirloin", twelfth.get("id"));
        assertEquals("ing_wagyu_sirloin", twelfth.get("modelId"));
        assertEquals("PAPER", twelfth.get("materialId"));

        for (Object raw : entries) {
            @SuppressWarnings("unchecked")
            Map<String, Object> entry = (Map<String, Object>) raw;
            assertFalse(((String) entry.get("sourceText")).isBlank(), String.valueOf(entry.get("id")));
            assertFalse(((String) entry.get("sourceText")).contains("ワールド探索で採取"),
                    String.valueOf(entry.get("id")));
        }

        Map<String, Object> parsed = MiniJson.parseObject(MiniJson.stringify(guide));
        assertEquals(48L, MiniJson.getLong(parsed, "count", 0L));
        assertEquals(48, MiniJson.getList(parsed, "entries").size());
    }

    @Test
    void seedShopItemWithGateOffIsUnlockedEvenWhenTraderLocked() {
        CookingConfig open = openGateConfig();
        assertFalse(open.requireFoodTraderUnlock());
        Map<String, Object> seed = CookingCompanionBridge.seedShopItem(CropType.RICE, open, false, 3L);
        assertEquals(Boolean.TRUE, seed.get("unlocked"), "gate off: seeds are not trader-locked");
        assertEquals(Boolean.FALSE, seed.get("lockedByTrader"));
        assertEquals("", seed.get("traderLocationHint"));
        assertEquals("", seed.get("lockedReason"));
        assertTrue(((String) seed.get("description")).contains("いつでも購入可能"),
                String.valueOf(seed.get("description")));
    }

    @Test
    void shopSectionIntegrationSeedGateAndDailyRequest() throws Exception {
        UUID uuid = UUID.randomUUID();
        Player player = fakePlayer(uuid);
        CookingCompanionBridge.SessionState st = new CookingCompanionBridge.SessionState();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("shop-section.db"))) {
            // Gate ON + trader locked: seeds locked, utensils locked, seasonings open.
            CookingCompanionBridge gated = new CookingCompanionBridge(CookingConfig.defaults(), db);
            Map<String, Object> lockedShop = gated.shopSection(player, st, false);
            @SuppressWarnings("unchecked")
            List<Object> lockedItems = (List<Object>) lockedShop.get("items");
            // 3 seasonings + 12 seeds + 5 utensils.
            assertEquals(20, lockedItems.size());
            int lockedSeeds = 0;
            int lockedUtensils = 0;
            int openSeasonings = 0;
            for (Object raw : lockedItems) {
                @SuppressWarnings("unchecked")
                Map<String, Object> item = (Map<String, Object>) raw;
                switch ((String) item.get("kind")) {
                    case "seed" -> {
                        lockedSeeds++;
                        assertEquals(Boolean.TRUE, item.get("lockedByTrader"), String.valueOf(item.get("sku")));
                        assertEquals(Boolean.FALSE, item.get("unlocked"));
                        assertEquals("TRADER_LOCKED", item.get("lockedReason"));
                    }
                    case "utensil" -> {
                        lockedUtensils++;
                        assertEquals(Boolean.TRUE, item.get("lockedByTrader"));
                        assertEquals(Boolean.FALSE, item.get("unlocked"));
                    }
                    case "seasoning" -> {
                        openSeasonings++;
                        assertEquals(Boolean.FALSE, item.get("lockedByTrader"));
                        assertEquals(Boolean.TRUE, item.get("unlocked"));
                    }
                    default -> fail("unexpected shop kind: " + item.get("kind"));
                }
            }
            assertEquals(12, lockedSeeds);
            assertEquals(5, lockedUtensils);
            assertEquals(3, openSeasonings);
            @SuppressWarnings("unchecked")
            Map<String, Object> daily = (Map<String, Object>) lockedShop.get("dailyRequest");
            assertNotNull(daily);
            assertEquals(DailyCookingRequest.forToday(CookingConfig.defaults()).ingredientId(),
                    daily.get("ingredientId"));
            assertEquals(0L, daily.get("heldCount"));
            assertEquals(Boolean.FALSE, daily.get("completed"));

            // Gate OFF + trader still locked: seeds unlock, utensils stay locked (unchanged).
            CookingCompanionBridge open = new CookingCompanionBridge(openGateConfig(), db);
            Map<String, Object> openShop = open.shopSection(player, st, false);
            @SuppressWarnings("unchecked")
            List<Object> openItems = (List<Object>) openShop.get("items");
            assertEquals(20, openItems.size());
            for (Object raw : openItems) {
                @SuppressWarnings("unchecked")
                Map<String, Object> item = (Map<String, Object>) raw;
                if ("seed".equals(item.get("kind"))) {
                    assertEquals(Boolean.TRUE, item.get("unlocked"), String.valueOf(item.get("sku")));
                    assertEquals(Boolean.FALSE, item.get("lockedByTrader"));
                    assertEquals("", item.get("lockedReason"));
                } else if ("utensil".equals(item.get("kind"))) {
                    assertEquals(Boolean.TRUE, item.get("lockedByTrader"),
                            "utensils keep existing trader-lock behaviour: " + item.get("sku"));
                }
            }
        }
    }

    @Test
    void ingredientSourceTextsAreParallelToIngredients() {
        List<IngredientToken> tokens = List.of(
                IngredientToken.ofTag(IngredientToken.TAG_ANY_FISH),
                IngredientToken.ofMaterial("WHEAT"),
                IngredientToken.ofIngredient(IngredientId.TOMATO),
                IngredientToken.ofCustomFish("torafugu"));
        List<String> sources = CookingCompanionBridge.ingredientSourceTexts(tokens);
        assertEquals(4, sources.size());
        assertTrue(sources.get(0).contains("釣り"), sources.get(0));
        assertTrue(sources.get(1).contains("小麦"), sources.get(1));
        assertFalse(sources.get(2).isBlank());
        assertTrue(sources.get(3).contains("釣り"), sources.get(3));
        assertEquals(List.of(), CookingCompanionBridge.ingredientSourceTexts(null));
        assertEquals(List.of(), CookingCompanionBridge.ingredientSourceTexts(List.of()));
    }
}
