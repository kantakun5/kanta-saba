package dev.fugu.cooking.catalog;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.core.CookingBuffCaps;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CatalogAndMatchingTest {
    @Test
    void catalogHasExactly30DishesWithValidModelsAndCappedBuffs() {
        List<DishDefinition> all = DishCatalog.allDishes();
        assertEquals(30, all.size());
        Set<String> ids = new HashSet<>();
        for (DishCategory category : DishCategory.values()) {
            assertEquals(6, DishCatalog.byCategory(category).size(), "6 dishes in " + category);
        }
        for (DishDefinition dish : all) {
            assertTrue(ids.add(dish.id()), "unique id: " + dish.id());
            assertEquals("dish_" + dish.id(), dish.itemModelId());
            assertFalse(dish.buffs().isEmpty());
            for (BuffSpec buff : dish.buffs()) {
                BuffSpec clamped = CookingBuffCaps.clamp(buff).orElseThrow(
                        () -> new AssertionError("buff must pass caps: " + dish.id() + " -> " + buff));
                assertEquals(buff.amplifier(), clamped.amplifier(), "amp within cap for " + dish.id());
                assertEquals(buff.durationSeconds(), clamped.durationSeconds(), "dur within cap for " + dish.id());
            }
            if (dish.isFeastPlatter()) {
                assertEquals("feast_" + dish.id() + "_full", dish.feastModelId(6, 6));
                assertEquals("feast_" + dish.id() + "_mid", dish.feastModelId(3, 6));
                assertEquals("feast_" + dish.id() + "_low", dish.feastModelId(1, 6));
            }
        }
    }

    @Test
    void ingredientsCropsAndSeasoningsIntegrity() {
        assertEquals(12, IngredientId.values().length);
        assertEquals(6, CropType.values().length);
        assertEquals(3, SeasoningType.values().length);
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
    void multisetRecipeMatchingSeparatesSeasoningsAndMatchesTags() {
        // Reversed order + seasoning + custom fish
        RecipeMatcher.MatchResult res = RecipeMatcher.match(
                DishStation.CAULDRON,
                List.of(
                        IngredientToken.ofIngredient(IngredientId.DASHI_KOMBU),
                        IngredientToken.ofSeasoning(SeasoningType.SECRET_DASHI),
                        IngredientToken.ofCustomFish("torafugu")));
        assertTrue(res.isStandardDish());
        assertEquals("fugu_sashimi", res.dish().orElseThrow().id());
        assertTrue(res.preferredStationMatched());
        assertEquals(List.of(SeasoningType.SECRET_DASHI), res.seasonings());

        // Wrong station still succeeds without preferred bonus
        RecipeMatcher.MatchResult wrongStation = RecipeMatcher.match(
                DishStation.SKILLET,
                List.of(
                        IngredientToken.ofCustomFish("kawa_fugu"),
                        IngredientToken.ofIngredient(IngredientId.DASHI_KOMBU)));
        assertTrue(wrongStation.isStandardDish());
        assertEquals("fugu_sashimi", wrongStation.dish().orElseThrow().id());
        assertFalse(wrongStation.preferredStationMatched());

        // tag:ANY_BEEF accepts wagyu_sirloin; tag:ANY_MUSHROOM accepts truffle
        RecipeMatcher.MatchResult bento = RecipeMatcher.match(
                DishStation.CAULDRON,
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
    void qualityLogicStarsDurationAndServings() {
        assertEquals(1.25, QualityLogic.effectiveMinigameTolerance(1.0, true), 1e-6);

        QualityLogic.QualityResult low = QualityLogic.evaluate(
                new QualityLogic.QualityInput(DishStation.CAULDRON, 0, false, false, 1, List.of(), null));
        assertEquals(1, low.stars());
        assertEquals(1.0, low.durationMultiplier(), 1e-6);

        QualityLogic.QualityResult mid = QualityLogic.evaluate(
                new QualityLogic.QualityInput(DishStation.SKILLET, 2, false, true, 4, List.of(), null));
        // score = 1 (minigame) + 1 (station) = 2; lv4 +10% ceil(0.2)=+1 => 3 => ★2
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
