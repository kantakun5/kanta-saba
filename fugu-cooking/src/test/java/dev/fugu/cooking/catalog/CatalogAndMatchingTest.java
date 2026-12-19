package dev.fugu.cooking.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.core.CookingBuffCaps;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CatalogAndMatchingTest {
    @Test
    void catalogHasExactly40DishesWithCategoryAndStationDistribution() {
        List<DishDefinition> all = DishCatalog.allDishes();
        assertEquals(40, all.size());
        assertEquals(
                Map.of(
                        DishCategory.JAPANESE_SEAFOOD, 9,
                        DishCategory.HEARTY_MEAT, 8,
                        DishCategory.EXPLORATION_WORK, 8,
                        DishCategory.SWEETS_DRINKS, 9,
                        DishCategory.FEAST_PLATTER, 6),
                categoryCounts());
        assertEquals(
                Map.of(
                        DishStation.CAULDRON, 7,
                        DishStation.SKILLET, 5,
                        DishStation.CUTTING_BOARD, 6,
                        DishStation.STONE_OVEN, 8,
                        DishStation.CAFE_COUNTER, 9,
                        DishStation.SMOKER_HEARTH, 5),
                stationCounts());

        Set<String> ids = new HashSet<>();
        for (DishDefinition dish : all) {
            assertTrue(ids.add(dish.id()), "unique id: " + dish.id());
            assertEquals("dish_" + dish.id(), dish.itemModelId());
            assertFalse(dish.buffs().isEmpty(), "buffs present: " + dish.id());
            assertFalse(dish.ingredients().isEmpty(), "ingredients present: " + dish.id());
            for (BuffSpec buff : dish.buffs()) {
                BuffSpec clamped = CookingBuffCaps.clamp(buff).orElseThrow(
                        () -> new AssertionError("buff must pass caps: " + dish.id() + " -> " + buff));
                assertEquals(buff.amplifier(), clamped.amplifier(), "amp within cap for " + dish.id());
                assertEquals(buff.durationSeconds(), clamped.durationSeconds(), "dur within cap for " + dish.id());
                assertTrue(CookingBuffCaps.isAllowedPositive(buff.effectType()),
                        "allowed effect " + buff.effectType() + " in " + dish.id());
            }
            if (dish.isFeastPlatter()) {
                assertEquals("feast_" + dish.id() + "_full", dish.feastModelId(6, 6));
                assertEquals("feast_" + dish.id() + "_mid", dish.feastModelId(3, 6));
                assertEquals("feast_" + dish.id() + "_low", dish.feastModelId(1, 6));
            }
        }
    }

    private static Map<DishCategory, Integer> categoryCounts() {
        Map<DishCategory, Integer> counts = new EnumMap<>(DishCategory.class);
        for (DishDefinition dish : DishCatalog.allDishes()) {
            counts.merge(dish.category(), 1, Integer::sum);
        }
        return counts;
    }

    private static Map<DishStation, Integer> stationCounts() {
        Map<DishStation, Integer> counts = new EnumMap<>(DishStation.class);
        for (DishDefinition dish : DishCatalog.allDishes()) {
            counts.merge(dish.preferredStation(), 1, Integer::sum);
        }
        return counts;
    }

    @Test
    void all40IngredientMultisetsArePairwiseCollisionFreeIncludingTags() {
        List<DishDefinition> all = DishCatalog.allDishes();
        for (int i = 0; i < all.size(); i++) {
            for (int j = i + 1; j < all.size(); j++) {
                DishDefinition a = all.get(i);
                DishDefinition b = all.get(j);
                assertFalse(recipesCanCollide(a, b),
                        "recipes must not both match one concrete multiset: " + a.id() + " vs " + b.id());
            }
        }
    }

    /**
     * True iff one concrete input multiset could satisfy both recipes: equal size and a
     * perfect bipartite matching between the two requirement lists where each paired
     * requirement pair has a non-empty concrete intersection (tag expansion included).
     */
    private static boolean recipesCanCollide(DishDefinition a, DishDefinition b) {
        List<IngredientToken> reqA = a.ingredients();
        List<IngredientToken> reqB = b.ingredients();
        if (reqA.size() != reqB.size()) {
            return false;
        }
        return canMatch(reqA, reqB, 0, new boolean[reqB.size()]);
    }

    private static boolean canMatch(List<IngredientToken> reqA, List<IngredientToken> reqB, int idx, boolean[] used) {
        if (idx == reqA.size()) {
            return true;
        }
        for (int k = 0; k < reqB.size(); k++) {
            if (!used[k] && requirementsIntersect(reqA.get(idx), reqB.get(k))) {
                used[k] = true;
                if (canMatch(reqA, reqB, idx + 1, used)) {
                    return true;
                }
                used[k] = false;
            }
        }
        return false;
    }

    private static boolean requirementsIntersect(IngredientToken a, IngredientToken b) {
        boolean aTag = a.kind() == IngredientToken.Kind.TAG;
        boolean bTag = b.kind() == IngredientToken.Kind.TAG;
        if (aTag && bTag) {
            // Distinct tags (ANY_FISH / ANY_BEEF / ANY_MUSHROOM) accept disjoint concrete sets.
            return a.id().equals(b.id());
        }
        if (aTag) {
            return a.matches(b);
        }
        if (bTag) {
            return b.matches(a);
        }
        return a.equals(b);
    }

    @Test
    void everyDishIsReachableFromConcreteTagExpansion() {
        for (DishDefinition dish : DishCatalog.allDishes()) {
            List<IngredientToken> concrete = new ArrayList<>();
            for (IngredientToken req : dish.ingredients()) {
                concrete.add(expandTag(req));
            }
            RecipeMatcher.MatchResult res = RecipeMatcher.match(dish.preferredStation(), concrete);
            assertTrue(res.isStandardDish(), "reachable: " + dish.id());
            assertEquals(dish.id(), res.dish().orElseThrow().id(), "exact dish for concrete expansion of " + dish.id());
            assertTrue(res.preferredStationMatched(), "preferred station for " + dish.id());
        }
    }

    private static IngredientToken expandTag(IngredientToken req) {
        if (req.kind() != IngredientToken.Kind.TAG) {
            return req;
        }
        return switch (req.id()) {
            case IngredientToken.TAG_ANY_FISH -> IngredientToken.ofCustomFish("torafugu");
            case IngredientToken.TAG_ANY_BEEF -> IngredientToken.ofIngredient(IngredientId.WAGYU_SIRLOIN);
            case IngredientToken.TAG_ANY_MUSHROOM -> IngredientToken.ofIngredient(IngredientId.TRUFFLE);
            default -> throw new AssertionError("unknown tag: " + req.id());
        };
    }

    @Test
    void ingredientsCropsAndSeasoningsIntegrity() {
        assertEquals(48, IngredientId.values().length);
        assertEquals(12, CropType.values().length);
        assertEquals(3, SeasoningType.values().length);
        assertEquals(6, DishStation.values().length);
        for (IngredientId ing : IngredientId.values()) {
            assertEquals("ing_" + ing.id(), ing.modelId());
            assertEquals(ing, IngredientId.byId(ing.id()).orElseThrow());
        }
        for (CropType crop : CropType.values()) {
            assertEquals("seed_" + crop.id(), crop.seedModelId());
            assertEquals("crop_" + crop.id() + "_stage_0", crop.stageModelId(0));
            assertEquals("crop_" + crop.id() + "_stage_3", crop.stageModelId(3));
            assertTrue(crop.harvestIngredient().isFromCrop());
        }
        assertEquals(100L, SeasoningType.SECRET_DASHI.priceCoins());
        assertEquals(200L, SeasoningType.SPECIAL_SPICE.priceCoins());
        assertEquals(500L, SeasoningType.GOLD_LEAF.priceCoins());
    }

    @Test
    void utensilTypeCatalogCoversAllFivePlaceableUtensils() {
        assertEquals(5, UtensilType.values().length);
        assertUtensil(UtensilType.IRON_SKILLET, "iron_skillet", DishStation.SKILLET, "iron_skillet", "iron_skillet_toss", 500L);
        assertUtensil(UtensilType.CUTTING_BOARD, "cutting_board", DishStation.CUTTING_BOARD, "cutting_board", "cutting_board_active", 500L);
        assertUtensil(UtensilType.STONE_OVEN, "stone_oven", DishStation.STONE_OVEN, "stone_oven", "stone_oven_baking", 800L);
        assertUtensil(UtensilType.CAFE_COUNTER, "cafe_counter", DishStation.CAFE_COUNTER, "cafe_counter", "cafe_counter_active", 400L);
        assertUtensil(UtensilType.SMOKER_HEARTH, "smoker_hearth", DishStation.SMOKER_HEARTH, "smoker_hearth", "smoker_hearth_smoking", 600L);

        for (UtensilType type : UtensilType.values()) {
            assertEquals(type, UtensilType.byId(type.id()).orElseThrow());
            assertEquals(type, UtensilType.byId("utensil:" + type.id()).orElseThrow());
            assertEquals(type, UtensilType.byStation(type.station()).orElseThrow());
        }
        assertTrue(UtensilType.byStation(DishStation.CAULDRON).isEmpty(), "cauldron is a vanilla block, no utensil");
        assertTrue(UtensilType.byId("no_such_utensil").isEmpty());
        assertTrue(UtensilType.byId("").isEmpty());
    }

    private static void assertUtensil(
            UtensilType type, String id, DishStation station, String idle, String active, long price) {
        assertEquals(id, type.id(), type.name());
        assertEquals(station, type.station(), type.name());
        assertEquals(idle, type.idleModelId(), type.name());
        assertEquals(active, type.activeModelId(), type.name());
        assertEquals(price, type.defaultPriceCoins(), type.name());
    }

    @Test
    void multisetRecipeMatchingSeparatesSeasoningsAndMatchesTags() {
        // Reversed order + seasoning + custom fish; fugu_sashimi prefers CUTTING_BOARD in v2.
        RecipeMatcher.MatchResult res = RecipeMatcher.match(
                DishStation.CUTTING_BOARD,
                List.of(
                        IngredientToken.ofIngredient(IngredientId.DASHI_KOMBU),
                        IngredientToken.ofSeasoning(SeasoningType.SECRET_DASHI),
                        IngredientToken.ofCustomFish("torafugu")));
        assertTrue(res.isStandardDish());
        assertEquals("fugu_sashimi", res.dish().orElseThrow().id());
        assertTrue(res.preferredStationMatched());
        assertEquals(List.of(SeasoningType.SECRET_DASHI), res.seasonings());

        // P1-1: wrong station must NOT become a standard dish; it falls to AI_CUSTOM.
        RecipeMatcher.MatchResult wrongStation = RecipeMatcher.match(
                DishStation.SKILLET,
                List.of(
                        IngredientToken.ofCustomFish("kawa_fugu"),
                        IngredientToken.ofIngredient(IngredientId.DASHI_KOMBU)));
        assertTrue(wrongStation.isAiCustom(), "wrong-station multiset match is AI_CUSTOM, not STANDARD_DISH");
        assertTrue(wrongStation.dish().isEmpty());
        assertFalse(wrongStation.preferredStationMatched());

        // tag:ANY_BEEF accepts wagyu_sirloin; tag:ANY_MUSHROOM accepts truffle
        RecipeMatcher.MatchResult bento = RecipeMatcher.match(
                DishStation.CUTTING_BOARD,
                List.of(
                        IngredientToken.ofIngredient(IngredientId.HERB),
                        IngredientToken.ofIngredient(IngredientId.WAGYU_SIRLOIN),
                        IngredientToken.ofMaterial("EGG"),
                        IngredientToken.ofIngredient(IngredientId.RICE)));
        assertTrue(bento.isStandardDish());
        assertEquals("adventurer_bento", bento.dish().orElseThrow().id());

        RecipeMatcher.MatchResult miso = RecipeMatcher.match(
                DishStation.CAULDRON,
                List.of(
                        IngredientToken.ofIngredient(IngredientId.ONION),
                        IngredientToken.ofIngredient(IngredientId.TRUFFLE),
                        IngredientToken.ofIngredient(IngredientId.DASHI_KOMBU)));
        assertTrue(miso.isStandardDish());
        assertEquals("miso_soup", miso.dish().orElseThrow().id());

        // New v2 dishes are reachable at their preferred stations.
        assertEquals("nigiri_sushi", RecipeMatcher.match(
                DishStation.CUTTING_BOARD,
                List.of(
                        IngredientToken.ofIngredient(IngredientId.RICE),
                        IngredientToken.ofCustomFish("madai"),
                        IngredientToken.ofIngredient(IngredientId.ROCK_SALT),
                        IngredientToken.ofMaterial("SUGAR"))).dish().orElseThrow().id());
        assertEquals("smoked_salmon", RecipeMatcher.match(
                DishStation.SMOKER_HEARTH,
                List.of(
                        IngredientToken.ofCustomFish("king_salmon"),
                        IngredientToken.ofIngredient(IngredientId.ROCK_SALT),
                        IngredientToken.ofIngredient(IngredientId.HERB))).dish().orElseThrow().id());
        assertEquals("matcha_latte", RecipeMatcher.match(
                DishStation.CAFE_COUNTER,
                List.of(
                        IngredientToken.ofIngredient(IngredientId.TEA_LEAF),
                        IngredientToken.ofMaterial("MILK_BUCKET"),
                        IngredientToken.ofMaterial("HONEY_BOTTLE"))).dish().orElseThrow().id());
    }

    @Test
    void everyStandardDishMatchesOnlyAtItsPreferredStationAcrossAllSixStations() {
        List<DishDefinition> all = DishCatalog.allDishes();
        assertEquals(40, all.size());
        assertEquals(6, DishStation.values().length);
        int standardCount = 0;
        int aiCustomCount = 0;
        for (DishDefinition dish : all) {
            List<IngredientToken> concrete = new ArrayList<>();
            for (IngredientToken req : dish.ingredients()) {
                concrete.add(expandTag(req));
            }
            for (DishStation station : DishStation.values()) {
                RecipeMatcher.MatchResult res = RecipeMatcher.match(station, concrete);
                if (station == dish.preferredStation()) {
                    assertEquals(RecipeMatcher.MatchKind.STANDARD_DISH, res.kind(),
                            dish.id() + " @ " + station);
                    assertTrue(res.isStandardDish(), dish.id() + " @ " + station);
                    assertEquals(dish.id(), res.dish().orElseThrow().id(),
                            dish.id() + " @ " + station);
                    assertTrue(res.preferredStationMatched(), dish.id() + " @ " + station);
                    standardCount++;
                } else {
                    assertEquals(RecipeMatcher.MatchKind.AI_CUSTOM, res.kind(),
                            dish.id() + " @ wrong station " + station);
                    assertTrue(res.isAiCustom(), dish.id() + " @ wrong station " + station);
                    assertTrue(res.dish().isEmpty(), dish.id() + " @ wrong station " + station);
                    assertFalse(res.preferredStationMatched(), dish.id() + " @ wrong station " + station);
                    aiCustomCount++;
                }
            }
        }
        assertEquals(40, standardCount, "40 dishes x 1 preferred station");
        assertEquals(200, aiCustomCount, "40 dishes x 5 wrong stations");
    }

    @Test
    void agedCheeseSubRecipeMatchesOnlyOnCauldronWithoutSeasoning() {
        List<IngredientToken> tokens = List.of(
                IngredientToken.ofMaterial("MILK_BUCKET"),
                IngredientToken.ofIngredient(IngredientId.ROCK_SALT));
        assertTrue(RecipeMatcher.match(DishStation.CAULDRON, tokens).isAgedCheeseSubRecipe());
        assertTrue(RecipeMatcher.match(DishStation.SKILLET, tokens).isAiCustom());

        // P2-4: Adding an expensive seasoning must NOT silently swallow it into aged cheese.
        List<IngredientToken> withSeasoning = List.of(
                IngredientToken.ofMaterial("MILK_BUCKET"),
                IngredientToken.ofIngredient(IngredientId.ROCK_SALT),
                IngredientToken.ofSeasoning(SeasoningType.GOLD_LEAF));
        assertFalse(RecipeMatcher.match(DishStation.CAULDRON, withSeasoning).isAgedCheeseSubRecipe());
    }

    @Test
    void qualityLogicMinigameBonusesForAllSixStations() {
        // 2-success stations: CAULDRON / STONE_OVEN / SMOKER_HEARTH
        for (DishStation station : List.of(DishStation.CAULDRON, DishStation.STONE_OVEN, DishStation.SMOKER_HEARTH)) {
            assertEquals(0, QualityLogic.minigameScoreBonus(station, 0), station.name());
            assertEquals(1, QualityLogic.minigameScoreBonus(station, 1), station.name());
            assertEquals(2, QualityLogic.minigameScoreBonus(station, 2), station.name());
            assertEquals(2, QualityLogic.minigameScoreBonus(station, 3), station.name());
        }
        // 3-success stations: SKILLET / CUTTING_BOARD / CAFE_COUNTER
        for (DishStation station : List.of(DishStation.SKILLET, DishStation.CUTTING_BOARD, DishStation.CAFE_COUNTER)) {
            assertEquals(0, QualityLogic.minigameScoreBonus(station, 0), station.name());
            assertEquals(1, QualityLogic.minigameScoreBonus(station, 1), station.name());
            assertEquals(1, QualityLogic.minigameScoreBonus(station, 2), station.name());
            assertEquals(2, QualityLogic.minigameScoreBonus(station, 3), station.name());
        }
    }

    @Test
    void qualityLogicForceThreeStarsFromStationIsDeterministic() {
        for (DishStation station : DishStation.values()) {
            QualityLogic.QualityResult forced = QualityLogic.evaluate(
                    new QualityLogic.QualityInput(station, 0, false, false, 1, List.of(), null, true));
            assertEquals(3, forced.stars(), "forceThreeStarsFromStation for " + station);
            assertTrue(forced.forceThreeStars(), station.name());
            assertEquals(1.5, forced.durationMultiplier(), 1e-6, station.name());

            QualityLogic.QualityResult unforced = QualityLogic.evaluate(
                    new QualityLogic.QualityInput(station, 0, false, false, 1, List.of(), null, false));
            assertEquals(1, unforced.stars(), "no bonus without force for " + station);
            assertFalse(unforced.forceThreeStars(), station.name());
        }
    }

    @Test
    void qualityLogicStarsDurationAndServings() {
        assertEquals(1.25, QualityLogic.effectiveMinigameTolerance(1.0, true), 1e-6);

        QualityLogic.QualityResult low = QualityLogic.evaluate(
                new QualityLogic.QualityInput(DishStation.CAULDRON, 0, false, false, 1, List.of(), null));
        assertEquals(1, low.stars());
        assertEquals(1.0, low.durationMultiplier(), 1e-6);

        QualityLogic.QualityResult mid = QualityLogic.evaluate(
                new QualityLogic.QualityInput(DishStation.SKILLET, 2, false, true, 4, List.of(), null));
        // score = 1 (minigame) + 1 (station) = 2; lv4 +10% ceil(0.2)=+1 => 3 => 2 stars
        assertEquals(3, mid.finalScore());
        assertEquals(2, mid.stars());
        assertEquals(1.25, mid.durationMultiplier(), 1e-6);
        assertTrue(mid.amplifierUpgrade());

        QualityLogic.QualityResult gold = QualityLogic.evaluate(
                new QualityLogic.QualityInput(
                        DishStation.CAULDRON,
                        0,
                        false,
                        false,
                        1,
                        List.of(SeasoningType.GOLD_LEAF, SeasoningType.SPECIAL_SPICE),
                        null));
        assertEquals(3, gold.stars());
        assertEquals(15, gold.extraDurationPercent());

        DishDefinition funamori = DishCatalog.byId("seafood_funamori").orElseThrow();
        List<BuffSpec> scaled = gold.applyToBuffs(funamori.buffs(), List.of());
        for (BuffSpec b : scaled) {
            assertTrue(b.durationSeconds() <= 600);
        }
        assertEquals(8, QualityLogic.computeFeastServings(
                6, 8, 10, FishBonusLogic.evaluate(List.of(FishBonusLogic.FishInput.of("golden_fugu_king", "LEGENDARY", 240.0)), funamori)));
    }
}
