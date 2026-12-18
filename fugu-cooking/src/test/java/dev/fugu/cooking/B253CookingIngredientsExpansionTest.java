package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.RecipeMatcher;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.farming.CropLogic;
import dev.fugu.cooking.gui.CookingGui;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** B-253: 6 new crops + 36 new ingredients, multi-drop rolls, cauldron sub-recipes, guide paging. */
class B253CookingIngredientsExpansionTest {

    /** Deterministic RNG returning queued {@code nextDouble()} values (then 0.999). */
    private static final class StubRng implements RandomGenerator {
        private final double[] values;
        private int index;
        private long counter;

        StubRng(double... values) {
            this.values = values;
        }

        @Override
        public long nextLong() {
            return counter++;
        }

        @Override
        public double nextDouble() {
            return index < values.length ? values[index++] : 0.999;
        }
    }

    private static List<IngredientId> ingredientsOf(List<CropLogic.DropRoll> rolls) {
        List<IngredientId> out = new ArrayList<>();
        for (CropLogic.DropRoll roll : rolls) {
            assertEquals(1, roll.amount());
            out.add(roll.ingredient());
        }
        return out;
    }

    private static int countEntity(String entity, int looting, int trials, IngredientId target, Random rng) {
        int hits = 0;
        for (int i = 0; i < trials; i++) {
            if (ingredientsOf(CropLogic.rollEntityDrops(entity, looting, rng)).contains(target)) {
                hits++;
            }
        }
        return hits;
    }

    private static int countBlock(
            String block, boolean silk, int fortune, int trials, IngredientId target, Random rng) {
        int hits = 0;
        for (int i = 0; i < trials; i++) {
            if (ingredientsOf(CropLogic.rollBlockIngredientDrops(block, silk, fortune, rng)).contains(target)) {
                hits++;
            }
        }
        return hits;
    }

    // ------------------------------------------------------------------ catalog

    @Test
    void catalogHas48Ingredients12CropsWithUniqueIdsNamesAndGroups() {
        assertEquals(48, IngredientId.values().length);
        assertEquals(12, CropType.values().length);
        assertNotNull(IngredientId.FoodGroup.FRUIT);

        Set<String> ingIds = new HashSet<>();
        Set<String> ingNames = new HashSet<>();
        int fromCrop = 0;
        for (IngredientId ing : IngredientId.values()) {
            assertTrue(ingIds.add(ing.id()), "unique ingredient id: " + ing.id());
            assertTrue(ingNames.add(ing.displayName()), "unique display name: " + ing.displayName());
            assertEquals(ing, IngredientId.byId(ing.id()).orElseThrow());
            assertEquals(ing, IngredientId.byId("ing:" + ing.id()).orElseThrow());
            assertEquals("ing_" + ing.id(), ing.modelId());
            if (ing.isFromCrop()) {
                fromCrop++;
            }
        }
        assertEquals(12, fromCrop, "12 crop-derived ingredients");
        assertEquals(36, IngredientId.values().length - fromCrop, "36 non-crop ingredients");

        Set<String> cropDerivedIds = new HashSet<>();
        for (IngredientId ing : IngredientId.values()) {
            if (ing.isFromCrop()) {
                cropDerivedIds.add(ing.id());
            }
        }
        assertEquals(
                Set.of("rice", "tomato", "onion", "chili", "tea_leaf", "herb",
                        "negi", "daikon", "cabbage", "sweet_potato", "soybean", "garlic"),
                cropDerivedIds);

        // New crop groups from the B-253 table.
        assertEquals(IngredientId.FoodGroup.VEGGIE, IngredientId.NEGI.foodGroup());
        assertEquals(IngredientId.FoodGroup.VEGGIE, IngredientId.DAIKON.foodGroup());
        assertEquals(IngredientId.FoodGroup.VEGGIE, IngredientId.CABBAGE.foodGroup());
        assertEquals(IngredientId.FoodGroup.GRAIN, IngredientId.SWEET_POTATO.foodGroup());
        assertEquals(IngredientId.FoodGroup.GRAIN, IngredientId.SOYBEAN.foodGroup());
        assertEquals(IngredientId.FoodGroup.VEGGIE, IngredientId.GARLIC.foodGroup());
        assertEquals(IngredientId.FoodGroup.FRUIT, IngredientId.STRAWBERRY.foodGroup());
        assertEquals(IngredientId.FoodGroup.FRUIT, IngredientId.MIKAN.foodGroup());
        assertEquals(IngredientId.FoodGroup.FRUIT, IngredientId.PEACH.foodGroup());
        assertEquals(IngredientId.FoodGroup.MEAT, IngredientId.CHICKEN_THIGH.foodGroup());
        assertEquals(IngredientId.FoodGroup.SEAFOOD, IngredientId.SCALLOP.foodGroup());
        assertEquals(IngredientId.FoodGroup.MUSHROOM, IngredientId.MATSUTAKE.foodGroup());
        assertEquals(IngredientId.FoodGroup.DAIRY, IngredientId.BUTTER.foodGroup());
        assertEquals(IngredientId.FoodGroup.SPICE, IngredientId.SESAME.foodGroup());
        assertEquals(IngredientId.FoodGroup.GRAIN, IngredientId.TOFU.foodGroup());

        Set<String> cropIds = new HashSet<>();
        for (CropType crop : CropType.values()) {
            assertTrue(cropIds.add(crop.id()), "unique crop id: " + crop.id());
            assertEquals(crop, CropType.byId(crop.id()).orElseThrow());
            assertTrue(crop.harvestIngredient().isFromCrop());
            assertEquals("seed_" + crop.id(), crop.seedModelId());
            assertEquals("crop_" + crop.id() + "_stage_3", crop.stageModelId(3));
        }
        assertEquals(
                Set.of("rice", "tomato", "onion", "chili", "tea_leaf", "herb",
                        "negi", "daikon", "cabbage", "sweet_potato", "soybean", "garlic"),
                cropIds);
        assertEquals("ねぎの種", CropType.NEGI.seedDisplayName());
        assertEquals("だいこんの種", CropType.DAIKON.seedDisplayName());
        assertEquals("キャベツの種", CropType.CABBAGE.seedDisplayName());
        assertEquals("さつまいもの種", CropType.SWEET_POTATO.seedDisplayName());
        assertEquals("大豆の種", CropType.SOYBEAN.seedDisplayName());
        assertEquals("にんにくの種", CropType.GARLIC.seedDisplayName());
        assertEquals("ねぎ", CropType.NEGI.displayName());
        assertEquals("大豆", CropType.SOYBEAN.displayName());
    }

    @Test
    void wildSeedPoolNowCoversNewCropsAndMatureRateUnchanged() {
        Random rng = new Random(777L);
        Set<CropType> seen = EnumSet.noneOf(CropType.class);
        for (int i = 0; i < 4000; i++) {
            CropLogic.rollWildSeedDrop("SHORT_GRASS", false, false, rng).ifPresent(seen::add);
        }
        for (CropType crop : List.of(
                CropType.NEGI, CropType.DAIKON, CropType.CABBAGE,
                CropType.SWEET_POTATO, CropType.SOYBEAN, CropType.GARLIC)) {
            assertTrue(seen.contains(crop), "new crop in wild seed pool: " + crop);
        }
        int matureHits = 0;
        for (int i = 0; i < 2000; i++) {
            if (CropLogic.rollWildSeedDrop("CARROTS", true, false, rng).isPresent()) {
                matureHits++;
            }
        }
        assertTrue(matureHits > 200 && matureHits < 400, "mature-crop 15% band, got " + matureHits);
        for (int i = 0; i < 200; i++) {
            assertTrue(CropLogic.rollWildSeedDrop("CARROTS", false, false, rng).isEmpty());
        }
    }

    // ------------------------------------------------------------------ entity drops

    @Test
    void newEntityDropsOccurAndExistingDropsKeepTheirRates() {
        Random rng = new Random(20261218L);
        assertTrue(countEntity("CHICKEN", 0, 2000, IngredientId.CHICKEN_THIGH, rng) > 150);
        assertTrue(countEntity("SHEEP", 0, 2000, IngredientId.LAMB_CHOP, rng) > 150);
        assertTrue(countEntity("SQUID", 0, 2000, IngredientId.SQUID_MEAT, rng) > 300);
        assertTrue(countEntity("GLOW_SQUID", 0, 2000, IngredientId.OCTOPUS, rng) > 200);
        assertTrue(countEntity("DROWNED", 0, 2000, IngredientId.OCTOPUS, rng) > 60);
        assertTrue(countEntity("DROWNED", 0, 2000, IngredientId.SHRIMP, rng) > 120);
        assertTrue(countEntity("DROWNED", 0, 2000, IngredientId.CRAB, rng) > 80);
        assertTrue(countEntity("GUARDIAN", 0, 2000, IngredientId.SHRIMP, rng) > 80);
        assertTrue(countEntity("GUARDIAN", 0, 2000, IngredientId.SCALLOP, rng) > 200);
        assertTrue(countEntity("ELDER_GUARDIAN", 5, 1000, IngredientId.SCALLOP, rng) > 400);

        int wagyu = countEntity("COW", 3, 2000, IngredientId.WAGYU_SIRLOIN, rng);
        assertTrue(wagyu > 180 && wagyu < 380, "existing wagyu 14% at looting3, got " + wagyu);
        assertTrue(countEntity("COW", 3, 2000, IngredientId.BEEF_TENDERLOIN, rng) > 120);
        int bacon = countEntity("PIG", 3, 2000, IngredientId.TONKOTSU_BACON, rng);
        assertTrue(bacon > 250 && bacon < 450, "existing bacon 17.5% at looting3, got " + bacon);
        assertTrue(countEntity("PIG", 3, 2000, IngredientId.PORK_BELLY, rng) > 180);

        // Legacy singular APIs still return only the existing drop.
        for (int i = 0; i < 500; i++) {
            CropLogic.rollEntityDrop("COW", 3, rng).ifPresent(roll ->
                    assertEquals(IngredientId.WAGYU_SIRLOIN, roll.ingredient()));
            CropLogic.rollEntityDrop("HOGLIN", 3, rng).ifPresent(roll ->
                    assertEquals(IngredientId.TONKOTSU_BACON, roll.ingredient()));
            assertTrue(CropLogic.rollEntityDrops("CREEPER", 3, rng).isEmpty());
        }
    }

    @Test
    void entityDropBoundariesCapsAndIndependentCoexistence() {
        // Existing + new rolls are independent: COW can drop both in one kill.
        assertEquals(
                List.of(IngredientId.WAGYU_SIRLOIN, IngredientId.BEEF_TENDERLOIN),
                ingredientsOf(CropLogic.rollEntityDrops("COW", 0, new StubRng(0.0, 0.0))));
        assertEquals(
                List.of(IngredientId.TONKOTSU_BACON, IngredientId.PORK_BELLY),
                ingredientsOf(CropLogic.rollEntityDrops("PIG", 0, new StubRng(0.0, 0.0))));
        assertEquals(
                List.of(IngredientId.OCTOPUS, IngredientId.SHRIMP, IngredientId.CRAB),
                ingredientsOf(CropLogic.rollEntityDrops("DROWNED", 0, new StubRng(0.0, 0.0, 0.0))));

        // Chicken thigh: 12% + 2%/Lv.
        assertEquals(List.of(IngredientId.CHICKEN_THIGH),
                ingredientsOf(CropLogic.rollEntityDrops("CHICKEN", 0, new StubRng(0.119))));
        assertTrue(CropLogic.rollEntityDrops("CHICKEN", 0, new StubRng(0.121)).isEmpty());
        assertEquals(List.of(IngredientId.CHICKEN_THIGH),
                ingredientsOf(CropLogic.rollEntityDrops("CHICKEN", 5, new StubRng(0.219))));

        // Elder guardian scallop is a flat 50% (no looting bonus).
        assertEquals(List.of(IngredientId.SCALLOP),
                ingredientsOf(CropLogic.rollEntityDrops("ELDER_GUARDIAN", 5, new StubRng(0.49))));
        assertTrue(CropLogic.rollEntityDrops("ELDER_GUARDIAN", 5, new StubRng(0.51)).isEmpty());

        // Guardian rolls shrimp (8%) then scallop (15%) independently.
        assertEquals(List.of(IngredientId.SHRIMP),
                ingredientsOf(CropLogic.rollEntityDrops("GUARDIAN", 0, new StubRng(0.0, 0.999))));
        assertEquals(List.of(IngredientId.SCALLOP),
                ingredientsOf(CropLogic.rollEntityDrops("GUARDIAN", 0, new StubRng(0.999, 0.0))));
    }

    // ------------------------------------------------------------------ block drops

    @Test
    void newBlockDropsOccurIndependentlyOfExistingDrops() {
        Random rng = new Random(424242L);
        assertTrue(countBlock("SHORT_GRASS", false, 0, 3000, IngredientId.SPINACH, rng) > 80);
        assertTrue(countBlock("SHORT_GRASS", false, 0, 3000, IngredientId.SESAME, rng) > 60);
        assertTrue(countBlock("SAND", false, 0, 3000, IngredientId.CLAM, rng) > 80);
        assertTrue(countBlock("GRAVEL", false, 0, 3000, IngredientId.CLAM, rng) > 80);
        assertTrue(countBlock("DIRT", false, 0, 3000, IngredientId.BURDOCK, rng) > 60);
        assertTrue(countBlock("GRASS_BLOCK", false, 0, 3000, IngredientId.BURDOCK, rng) > 60);
        assertTrue(countBlock("MUD", false, 0, 3000, IngredientId.LOTUS_ROOT, rng) > 150);
        assertTrue(countBlock("CLAY", false, 0, 3000, IngredientId.LOTUS_ROOT, rng) > 150);
        assertTrue(countBlock("BAMBOO", false, 0, 3000, IngredientId.BAMBOO_SHOOT, rng) > 60);
        assertTrue(countBlock("BROWN_MUSHROOM", false, 0, 3000, IngredientId.SHIITAKE, rng) > 150);
        assertTrue(countBlock("BROWN_MUSHROOM", false, 0, 3000, IngredientId.TRUFFLE, rng) > 200);
        assertTrue(countBlock("RED_MUSHROOM", false, 0, 3000, IngredientId.MATSUTAKE, rng) > 60);
        assertTrue(countBlock("PODZOL", false, 0, 3000, IngredientId.ENOKI, rng) > 100);
        assertTrue(countBlock("SWEET_BERRY_BUSH", false, 0, 3000, IngredientId.STRAWBERRY, rng) > 180);
        assertTrue(countBlock("OAK_LEAVES", false, 0, 3000, IngredientId.MIKAN, rng) > 60);
        assertTrue(countBlock("CHERRY_LEAVES", false, 0, 3000, IngredientId.PEACH, rng) > 60);

        // Leaf families are disjoint.
        for (int i = 0; i < 500; i++) {
            assertFalse(ingredientsOf(CropLogic.rollBlockIngredientDrops("OAK_LEAVES", false, 0, rng))
                    .contains(IngredientId.PEACH));
            assertFalse(ingredientsOf(CropLogic.rollBlockIngredientDrops("CHERRY_LEAVES", false, 0, rng))
                    .contains(IngredientId.MIKAN));
            // Legacy singular block API never yields the new ingredients.
            CropLogic.rollBlockIngredientDrop("BROWN_MUSHROOM", false, 0, rng).ifPresent(roll ->
                    assertEquals(IngredientId.TRUFFLE, roll.ingredient()));
            assertTrue(CropLogic.rollBlockIngredientDrop("SHORT_GRASS", false, 0, rng).isEmpty());
        }

        // Existing + new mushroom drops coexist (independent rolls).
        assertEquals(List.of(IngredientId.TRUFFLE, IngredientId.SHIITAKE),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("BROWN_MUSHROOM", false, 0, new StubRng(0.0, 0.0))));
        assertEquals(List.of(IngredientId.SHIITAKE),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("BROWN_MUSHROOM", false, 0, new StubRng(0.999, 0.0))));
        assertEquals(List.of(IngredientId.MATSUTAKE),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("RED_MUSHROOM", false, 0, new StubRng(0.999, 0.0))));
        assertEquals(List.of(IngredientId.ENOKI),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("PODZOL", false, 0, new StubRng(0.999, 0.0))));
    }

    @Test
    void blockDropFortuneCapsAndSilkTouchExclusion() {
        // Clam: 5% + 1%/Lv capped at 9%.
        assertEquals(List.of(IngredientId.CLAM),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("SAND", false, 0, new StubRng(0.049))));
        assertTrue(CropLogic.rollBlockIngredientDrops("SAND", false, 0, new StubRng(0.051)).isEmpty());
        assertEquals(List.of(IngredientId.CLAM),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("GRAVEL", false, 5, new StubRng(0.085))));
        assertTrue(CropLogic.rollBlockIngredientDrops("GRAVEL", false, 5, new StubRng(0.095)).isEmpty());
        // Lotus root: 8% + 1%/Lv capped at 12% (fortune level itself clamped to 5 first).
        assertEquals(List.of(IngredientId.LOTUS_ROOT),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("MUD", false, 99, new StubRng(0.119))));
        assertTrue(CropLogic.rollBlockIngredientDrops("MUD", false, 99, new StubRng(0.121)).isEmpty());
        // Bamboo shoot: 4% + 1%/Lv capped at 8%.
        assertEquals(List.of(IngredientId.BAMBOO_SHOOT),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("BAMBOO_SAPLING", false, 5, new StubRng(0.079))));
        assertTrue(CropLogic.rollBlockIngredientDrops("BAMBOO_SAPLING", false, 5, new StubRng(0.081)).isEmpty());

        // Every new block drop is excluded under Silk Touch.
        Random rng = new Random(99L);
        for (String block : List.of(
                "SAND", "GRAVEL", "DIRT", "GRASS_BLOCK", "MUD", "CLAY", "BAMBOO", "BAMBOO_SAPLING",
                "BROWN_MUSHROOM", "RED_MUSHROOM", "PODZOL", "SWEET_BERRY_BUSH",
                "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN",
                "OAK_LEAVES", "BIRCH_LEAVES", "SPRUCE_LEAVES", "DARK_OAK_LEAVES", "MANGROVE_LEAVES",
                "AZALEA_LEAVES", "FLOWERING_AZALEA_LEAVES",
                "JUNGLE_LEAVES", "ACACIA_LEAVES", "CHERRY_LEAVES")) {
            for (int i = 0; i < 30; i++) {
                assertTrue(CropLogic.rollBlockIngredientDrops(block, true, 3, rng).isEmpty(),
                        "silk touch excludes new drops: " + block);
            }
        }
        // Existing kelp behavior is unchanged: kombu still drops under Silk Touch.
        assertEquals(List.of(IngredientId.DASHI_KOMBU),
                ingredientsOf(CropLogic.rollBlockIngredientDrops("KELP", true, 0, new StubRng(0.0))));
    }

    // ------------------------------------------------------------------ cauldron sub-recipes

    private static IngredientToken mat(String name) {
        return IngredientToken.ofMaterial(name);
    }

    private static IngredientToken ing(IngredientId id) {
        return IngredientToken.ofIngredient(id);
    }

    @Test
    void cauldronSubRecipeTableMatchesSpecExactly() {
        Map<String, RecipeMatcher.CauldronSubRecipe> expected = Map.ofEntries(
                Map.entry("aged_cheese", new RecipeMatcher.CauldronSubRecipe(
                        "aged_cheese", List.of(mat("MILK_BUCKET"), ing(IngredientId.ROCK_SALT)),
                        IngredientId.AGED_CHEESE, 2, 1_600L)),
                Map.entry("fresh_cream", new RecipeMatcher.CauldronSubRecipe(
                        "fresh_cream", List.of(mat("MILK_BUCKET"), mat("SUGAR")),
                        IngredientId.FRESH_CREAM, 2, 1_600L)),
                Map.entry("butter", new RecipeMatcher.CauldronSubRecipe(
                        "butter", List.of(ing(IngredientId.FRESH_CREAM), ing(IngredientId.ROCK_SALT)),
                        IngredientId.BUTTER, 1, 1_600L)),
                Map.entry("yogurt", new RecipeMatcher.CauldronSubRecipe(
                        "yogurt", List.of(mat("MILK_BUCKET"), mat("SWEET_BERRIES")),
                        IngredientId.YOGURT, 2, 1_600L)),
                Map.entry("soy_sauce", new RecipeMatcher.CauldronSubRecipe(
                        "soy_sauce", List.of(ing(IngredientId.SOYBEAN), mat("WHEAT"), ing(IngredientId.ROCK_SALT)),
                        IngredientId.SOY_SAUCE, 1, 2_400L)),
                Map.entry("miso", new RecipeMatcher.CauldronSubRecipe(
                        "miso", List.of(ing(IngredientId.SOYBEAN), ing(IngredientId.RICE), ing(IngredientId.ROCK_SALT)),
                        IngredientId.MISO, 1, 2_400L)),
                Map.entry("mirin", new RecipeMatcher.CauldronSubRecipe(
                        "mirin", List.of(ing(IngredientId.RICE), mat("SUGAR")),
                        IngredientId.MIRIN, 1, 1_600L)),
                Map.entry("tofu", new RecipeMatcher.CauldronSubRecipe(
                        "tofu", List.of(ing(IngredientId.SOYBEAN), ing(IngredientId.ROCK_SALT)),
                        IngredientId.TOFU, 2, 1_600L)),
                Map.entry("flour", new RecipeMatcher.CauldronSubRecipe(
                        "flour", List.of(mat("WHEAT"), mat("WHEAT")),
                        IngredientId.FLOUR, 2, 1_600L)),
                Map.entry("panko", new RecipeMatcher.CauldronSubRecipe(
                        "panko", List.of(mat("BREAD")),
                        IngredientId.PANKO, 2, 1_600L)));

        List<RecipeMatcher.CauldronSubRecipe> table = RecipeMatcher.cauldronSubRecipes();
        assertEquals(10, table.size());
        Set<String> ids = new HashSet<>();
        Set<IngredientId> outputs = new HashSet<>();
        Set<List<IngredientToken>> multisets = new HashSet<>();
        for (RecipeMatcher.CauldronSubRecipe recipe : table) {
            assertTrue(ids.add(recipe.id()), "unique sub-recipe id: " + recipe.id());
            assertTrue(outputs.add(recipe.output()), "unique output: " + recipe.output());
            assertTrue(multisets.add(recipe.ingredients()), "unique multiset: " + recipe.id());
            RecipeMatcher.CauldronSubRecipe want = expected.get(recipe.id());
            assertNotNull(want, "unexpected sub-recipe: " + recipe.id());
            assertEquals(want.output(), recipe.output(), recipe.id());
            assertEquals(want.outputCount(), recipe.outputCount(), recipe.id());
            assertEquals(want.simmerMs(), recipe.simmerMs(), recipe.id());
            List<IngredientToken> wantSorted = new ArrayList<>(want.ingredients());
            wantSorted.sort(null);
            assertEquals(wantSorted, recipe.ingredients(), recipe.id());
        }
        assertEquals(expected.keySet(), ids);
    }

    @Test
    void cauldronSubRecipesMatchOnlyOnCauldronWithoutSeasoning() {
        for (RecipeMatcher.CauldronSubRecipe recipe : RecipeMatcher.cauldronSubRecipes()) {
            List<IngredientToken> reversed = new ArrayList<>(recipe.ingredients());
            java.util.Collections.reverse(reversed);

            RecipeMatcher.MatchResult matched = RecipeMatcher.match(DishStation.CAULDRON, reversed);
            assertTrue(matched.isCauldronSubRecipe(), recipe.id());
            assertTrue(matched.dish().isEmpty(), recipe.id());
            assertEquals(recipe, matched.cauldronSubRecipe().orElseThrow(), recipe.id());
            boolean aged = "aged_cheese".equals(recipe.id());
            assertEquals(aged, matched.isAgedCheeseSubRecipe(), recipe.id());
            assertEquals(
                    aged ? RecipeMatcher.MatchKind.AGED_CHEESE_SUB_RECIPE
                            : RecipeMatcher.MatchKind.CAULDRON_SUB_RECIPE,
                    matched.kind(), recipe.id());
            assertTrue(RecipeMatcher.isCauldronSubRecipe(DishStation.CAULDRON, reversed), recipe.id());

            // Wrong station: never a sub-recipe (falls through to AI custom).
            RecipeMatcher.MatchResult wrong = RecipeMatcher.match(DishStation.SKILLET, reversed);
            assertFalse(wrong.isCauldronSubRecipe(), recipe.id());
            assertEquals(RecipeMatcher.MatchKind.AI_CUSTOM, wrong.kind(), recipe.id());

            // A seasoning must not be swallowed by a sub-recipe.
            List<IngredientToken> withSeasoning = new ArrayList<>(reversed);
            withSeasoning.add(IngredientToken.ofSeasoning(SeasoningType.GOLD_LEAF));
            assertFalse(
                    RecipeMatcher.match(DishStation.CAULDRON, withSeasoning).isCauldronSubRecipe(), recipe.id());

            boolean milkRecipe = recipe.ingredients().stream()
                    .anyMatch(t -> t.canonical().equals("mat:MILK_BUCKET"));
            assertEquals(milkRecipe, recipe.consumesMilkBucket(), recipe.id());
        }
        assertTrue(RecipeMatcher.cauldronSubRecipes().stream()
                .filter(r -> r.consumesMilkBucket())
                .map(RecipeMatcher.CauldronSubRecipe::id)
                .toList()
                .equals(List.of("aged_cheese", "fresh_cream", "yogurt")));
    }

    @Test
    void cauldronSubRecipesNeverCollideWithThe40StandardDishes() {
        // No sub-recipe input multiset resolves to a standard dish at any station.
        for (RecipeMatcher.CauldronSubRecipe recipe : RecipeMatcher.cauldronSubRecipes()) {
            for (DishStation station : DishStation.values()) {
                RecipeMatcher.MatchResult res = RecipeMatcher.match(station, recipe.ingredients());
                assertFalse(res.isStandardDish(), recipe.id() + " @ " + station);
            }
        }
        // Spec-called-out inputs explicitly.
        for (List<IngredientToken> tokens : List.of(
                List.of(mat("WHEAT"), mat("WHEAT")),
                List.of(mat("BREAD")),
                List.of(ing(IngredientId.SOYBEAN), ing(IngredientId.ROCK_SALT)))) {
            for (DishStation station : DishStation.values()) {
                assertFalse(RecipeMatcher.match(station, tokens).isStandardDish(),
                        tokens + " @ " + station);
            }
        }
        // And no standard dish is shadowed by a sub-recipe at its preferred station.
        for (DishDefinition dish : DishCatalog.allDishes()) {
            List<IngredientToken> concrete = new ArrayList<>();
            for (IngredientToken req : dish.ingredients()) {
                concrete.add(req.kind() == IngredientToken.Kind.TAG
                        ? switch (req.id()) {
                            case IngredientToken.TAG_ANY_FISH -> IngredientToken.ofCustomFish("torafugu");
                            case IngredientToken.TAG_ANY_BEEF -> ing(IngredientId.WAGYU_SIRLOIN);
                            case IngredientToken.TAG_ANY_MUSHROOM -> ing(IngredientId.TRUFFLE);
                            default -> throw new AssertionError("unknown tag: " + req.id());
                        }
                        : req);
            }
            RecipeMatcher.MatchResult res = RecipeMatcher.match(dish.preferredStation(), concrete);
            assertTrue(res.isStandardDish(), "dish still reachable: " + dish.id());
            assertEquals(dish.id(), res.dish().orElseThrow().id(), dish.id());
        }
    }

    // ------------------------------------------------------------------ guide paging

    @Test
    void guidePagingCoversAll12CropsAnd36GatheredIngredientsWithin54Slots() {
        assertEquals(48, CookingGui.guideEntryCount());
        assertEquals(3, CookingGui.guidePageCount());
        assertEquals(18, CookingGui.GUIDE_PAGE_SIZE);
        assertTrue(CookingGui.GUIDE_FIRST_SLOT + CookingGui.GUIDE_PAGE_SIZE - 1 < 45,
                "guide slots stay above the bottom bar (45..53)");

        assertEquals(18, CookingGui.guidePageEntries(0).size());
        assertEquals(18, CookingGui.guidePageEntries(1).size());
        assertEquals(12, CookingGui.guidePageEntries(2).size());
        assertEquals(CookingGui.guidePageEntries(0), CookingGui.guidePageEntries(-5));
        assertEquals(CookingGui.guidePageEntries(2), CookingGui.guidePageEntries(99));

        Set<String> keys = new HashSet<>();
        Set<String> cropIds = new HashSet<>();
        Set<String> gatheredIds = new HashSet<>();
        for (int page = 0; page < CookingGui.guidePageCount(); page++) {
            for (CookingGui.GuideEntry entry : CookingGui.guidePageEntries(page)) {
                String key = (entry.crop() ? "seed:" : "ing:") + entry.id();
                assertTrue(keys.add(key), "unique guide entry: " + key);
                if (entry.crop()) {
                    cropIds.add(entry.id());
                } else {
                    gatheredIds.add(entry.id());
                }
            }
        }
        assertEquals(48, keys.size());
        Set<String> wantCrops = new HashSet<>();
        for (CropType crop : CropType.values()) {
            wantCrops.add(crop.id());
        }
        assertEquals(wantCrops, cropIds);
        Set<String> wantGathered = new HashSet<>();
        for (IngredientId ing : CookingGui.guideGatheredIngredients()) {
            wantGathered.add(ing.id());
        }
        assertEquals(36, wantGathered.size());
        assertEquals(wantGathered, gatheredIds);

        List<CookingGui.GuideEntry> all = CookingGui.guideEntries();
        assertEquals(new CookingGui.GuideEntry(true, "rice", "稲の種"), all.get(0));
        assertTrue(all.get(11).crop() && all.get(11).id().equals("garlic"));
        assertEquals(new CookingGui.GuideEntry(false, "wagyu_sirloin", "和牛サーロイン"), all.get(12));
        assertTrue(all.stream().anyMatch(e -> !e.crop() && e.id().equals("aged_cheese")));
        assertTrue(all.stream().anyMatch(e -> !e.crop() && e.id().equals("sesame")));
    }
}
