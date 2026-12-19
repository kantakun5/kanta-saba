package dev.fugu.cooking.catalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Order-independent multiset recipe matcher.
 * Separates seasonings from main ingredients, matches tags ({@code tag:ANY_FISH}, {@code tag:ANY_BEEF},
 * {@code tag:ANY_MUSHROOM}), detects the B-253 cauldron sub-recipe table (10 ingredient-crafting
 * recipes including the legacy {@code MILK_BUCKET + rock_salt -> aged_cheese x2}), and reports
 * preferred-station match bonus. {@code AGED_CHEESE_SUB_RECIPE} / {@code isAgedCheeseSubRecipe()}
 * are kept for backward compatibility and match only the aged-cheese entry.
 */
public final class RecipeMatcher {
    public enum MatchKind {
        STANDARD_DISH,
        AGED_CHEESE_SUB_RECIPE,
        CAULDRON_SUB_RECIPE,
        AI_CUSTOM
    }

    /**
     * One cauldron ingredient-crafting recipe (B-253 generalization of aged cheese).
     * {@code ingredients} is the sorted canonical multiset; {@code simmerMs} is the
     * required simmer time in the cauldron.
     */
    public record CauldronSubRecipe(
            String id,
            List<IngredientToken> ingredients,
            IngredientId output,
            int outputCount,
            long simmerMs) {

        public CauldronSubRecipe {
            Objects.requireNonNull(id, "id");
            ingredients = List.copyOf(Objects.requireNonNull(ingredients, "ingredients"));
            Objects.requireNonNull(output, "output");
            if (outputCount < 1) {
                throw new IllegalArgumentException("outputCount must be >= 1");
            }
            if (simmerMs < 0) {
                throw new IllegalArgumentException("simmerMs must be >= 0");
            }
        }

        /** True when this recipe consumes a milk bucket (an empty bucket is returned on completion). */
        public boolean consumesMilkBucket() {
            return ingredients.stream().anyMatch(t -> "mat:MILK_BUCKET".equals(t.canonical()));
        }
    }

    public record MatchResult(
            MatchKind kind,
            Optional<DishDefinition> dish,
            boolean preferredStationMatched,
            List<IngredientToken> mainIngredients,
            List<SeasoningType> seasonings) {

        public boolean isStandardDish() {
            return kind == MatchKind.STANDARD_DISH && dish.isPresent();
        }

        public boolean isAgedCheeseSubRecipe() {
            return kind == MatchKind.AGED_CHEESE_SUB_RECIPE;
        }

        /** True for any cauldron sub-recipe (aged cheese plus the 9 B-253 ingredient recipes). */
        public boolean isCauldronSubRecipe() {
            return kind == MatchKind.AGED_CHEESE_SUB_RECIPE || kind == MatchKind.CAULDRON_SUB_RECIPE;
        }

        /** The matched cauldron sub-recipe table entry, when {@link #isCauldronSubRecipe()}. */
        public Optional<CauldronSubRecipe> cauldronSubRecipe() {
            if (!isCauldronSubRecipe()) {
                return Optional.empty();
            }
            return RecipeMatcher.cauldronSubRecipes().stream()
                    .filter(recipe -> recipe.ingredients().equals(mainIngredients))
                    .findFirst();
        }

        public boolean isAiCustom() {
            return kind == MatchKind.AI_CUSTOM;
        }
    }

    private static final IngredientToken MILK_TOKEN = IngredientToken.ofMaterial("MILK_BUCKET");
    private static final IngredientToken ROCK_SALT_TOKEN = IngredientToken.ofIngredient(IngredientId.ROCK_SALT);

    /** B-253 cauldron ingredient-crafting table (10 entries; aged_cheese is the unchanged legacy entry). */
    private static final List<CauldronSubRecipe> CAULDRON_SUB_RECIPES = List.of(
            subRecipe("aged_cheese", IngredientId.AGED_CHEESE, 2, 1_600L,
                    MILK_TOKEN, ROCK_SALT_TOKEN),
            subRecipe("fresh_cream", IngredientId.FRESH_CREAM, 2, 1_600L,
                    MILK_TOKEN, IngredientToken.ofMaterial("SUGAR")),
            subRecipe("butter", IngredientId.BUTTER, 1, 1_600L,
                    IngredientToken.ofIngredient(IngredientId.FRESH_CREAM), ROCK_SALT_TOKEN),
            subRecipe("yogurt", IngredientId.YOGURT, 2, 1_600L,
                    MILK_TOKEN, IngredientToken.ofMaterial("SWEET_BERRIES")),
            subRecipe("soy_sauce", IngredientId.SOY_SAUCE, 1, 2_400L,
                    IngredientToken.ofIngredient(IngredientId.SOYBEAN),
                    IngredientToken.ofMaterial("WHEAT"), ROCK_SALT_TOKEN),
            subRecipe("miso", IngredientId.MISO, 1, 2_400L,
                    IngredientToken.ofIngredient(IngredientId.SOYBEAN),
                    IngredientToken.ofIngredient(IngredientId.RICE), ROCK_SALT_TOKEN),
            subRecipe("mirin", IngredientId.MIRIN, 1, 1_600L,
                    IngredientToken.ofIngredient(IngredientId.RICE),
                    IngredientToken.ofMaterial("SUGAR")),
            subRecipe("tofu", IngredientId.TOFU, 2, 1_600L,
                    IngredientToken.ofIngredient(IngredientId.SOYBEAN), ROCK_SALT_TOKEN),
            subRecipe("flour", IngredientId.FLOUR, 2, 1_600L,
                    IngredientToken.ofMaterial("WHEAT"), IngredientToken.ofMaterial("WHEAT")),
            subRecipe("panko", IngredientId.PANKO, 2, 1_600L,
                    IngredientToken.ofMaterial("BREAD")));

    private static CauldronSubRecipe subRecipe(
            String id, IngredientId output, int outputCount, long simmerMs, IngredientToken... tokens) {
        List<IngredientToken> sorted = new ArrayList<>(List.of(tokens));
        Collections.sort(sorted);
        return new CauldronSubRecipe(id, sorted, output, outputCount, simmerMs);
    }

    public static List<CauldronSubRecipe> cauldronSubRecipes() {
        return CAULDRON_SUB_RECIPES;
    }

    /** Matches the cauldron sub-recipe table (CAULDRON station only, order-independent multiset). */
    public static Optional<CauldronSubRecipe> matchCauldronSubRecipe(DishStation station, List<IngredientToken> mains) {
        if (station != DishStation.CAULDRON || mains == null || mains.isEmpty()) {
            return Optional.empty();
        }
        List<IngredientToken> sorted = new ArrayList<>();
        for (IngredientToken token : mains) {
            if (token != null) {
                sorted.add(token);
            }
        }
        Collections.sort(sorted);
        for (CauldronSubRecipe recipe : CAULDRON_SUB_RECIPES) {
            if (recipe.ingredients().equals(sorted)) {
                return Optional.of(recipe);
            }
        }
        return Optional.empty();
    }

    public static boolean isCauldronSubRecipe(DishStation station, List<IngredientToken> mains) {
        return matchCauldronSubRecipe(station, mains).isPresent();
    }

    private RecipeMatcher() {}

    /** 既存 40 種のみを対象とする照合（ボス料理は解禁ゲート OFF として扱う。従来動作を完全維持）。 */
    public static MatchResult match(DishStation station, List<IngredientToken> rawTokens) {
        return match(station, rawTokens, false);
    }

    /**
     * レガシー（ゲートのみ）照合。後方互換のためゲートON時はレベル要件を適用せず
     * ボス料理4種すべてを候補にする。レベルを適用する通常経路は
     * {@link #match(DishStation, List, boolean, int)} を使うこと。
     *
     * @param bossDishesEnabled {@code boss-dishes.enabled}（既定 OFF）。ON のときのみ
     *        B-251 ボス料理 4 種を照合対象に含める。OFF のときボス料理の食材集合は
     *        従来どおり {@link MatchKind#AI_CUSTOM} に倒れる（定番 40 種とは衝突しない）。
     */
    public static MatchResult match(DishStation station, List<IngredientToken> rawTokens, boolean bossDishesEnabled) {
        return match(station, rawTokens, bossDishesEnabled,
                bossDishesEnabled ? BossDishUnlock.ADVANCED_LEVEL : 1);
    }

    /**
     * B-268: ゲート+生活職レベル付き照合。ロックされたボス料理は候補に含めない
     * （ゲートON・Lv10 では基本2種のみ、Lv30 で4種、Lv&lt;10 では候補なし）。
     * 精錬残滓を含む入力がロック中/一致しない場合はここでは {@link MatchKind#AI_CUSTOM}
     * へ倒れるため、ステーション側は調理開始前に
     * {@link BossResidueTokens#isRefinedStartBlocked} で開始を拒否し食材を保持すること
     * （精錬残滓がAI創作で消費されないようにする）。
     */
    public static MatchResult match(
            DishStation station, List<IngredientToken> rawTokens, boolean bossDishesEnabled, int harvesterLevel) {
        Objects.requireNonNull(station, "station");
        List<IngredientToken> mains = new ArrayList<>();
        List<SeasoningType> seasonings = new ArrayList<>();
        if (rawTokens != null) {
            for (IngredientToken token : rawTokens) {
                if (token == null) {
                    continue;
                }
                if (token.kind() == IngredientToken.Kind.SEASONING) {
                    token.asSeasoning().ifPresent(seasonings::add);
                } else {
                    mains.add(token);
                }
            }
        }
        Collections.sort(mains);
        List<IngredientToken> canonicalMains = List.copyOf(mains);
        List<SeasoningType> cleanSeasonings = List.copyOf(seasonings);

        if (cleanSeasonings.isEmpty()) {
            Optional<CauldronSubRecipe> subRecipe = matchCauldronSubRecipe(station, canonicalMains);
            if (subRecipe.isPresent()) {
                MatchKind kind = "aged_cheese".equals(subRecipe.get().id())
                        ? MatchKind.AGED_CHEESE_SUB_RECIPE
                        : MatchKind.CAULDRON_SUB_RECIPE;
                return new MatchResult(kind, Optional.empty(), true, canonicalMains, cleanSeasonings);
            }
        }

        // P1-1: standard dishes require a strict preferred-station match. A multiset
        // match on any other station is an AI custom recipe, never STANDARD_DISH.
        DishDefinition bestMatch = null;
        for (DishDefinition candidate : DishCatalog.visibleDishes(bossDishesEnabled, harvesterLevel)) {
            if (candidate.preferredStation() != station) {
                continue;
            }
            if (matchesMultiset(candidate.ingredients(), canonicalMains)) {
                bestMatch = candidate;
                break;
            }
        }

        if (bestMatch != null) {
            return new MatchResult(
                    MatchKind.STANDARD_DISH,
                    Optional.of(bestMatch),
                    bestMatch.preferredStation() == station,
                    canonicalMains,
                    cleanSeasonings);
        }
        return new MatchResult(
                MatchKind.AI_CUSTOM, Optional.empty(), false, canonicalMains, cleanSeasonings);
    }

    /** Legacy compatibility: true only for the aged-cheese entry (milk bucket + rock salt on a cauldron). */
    public static boolean isAgedCheeseSubRecipe(DishStation station, List<IngredientToken> mains) {
        return matchCauldronSubRecipe(station, mains)
                .map(recipe -> "aged_cheese".equals(recipe.id()))
                .orElse(false);
    }

    static boolean matchesMultiset(List<IngredientToken> required, List<IngredientToken> inputs) {
        if (required == null || inputs == null || required.size() != inputs.size()) {
            return false;
        }
        // Put concrete requirements before tag requirements to avoid greedy mispairing.
        List<IngredientToken> orderedReq = new ArrayList<>(required);
        orderedReq.sort((a, b) -> {
            boolean aTag = a.kind() == IngredientToken.Kind.TAG;
            boolean bTag = b.kind() == IngredientToken.Kind.TAG;
            if (aTag != bTag) {
                return aTag ? 1 : -1;
            }
            return a.compareTo(b);
        });
        boolean[] used = new boolean[inputs.size()];
        return backtrackMatch(orderedReq, 0, inputs, used);
    }

    private static boolean backtrackMatch(
            List<IngredientToken> req, int idx, List<IngredientToken> inputs, boolean[] used) {
        if (idx == req.size()) {
            return true;
        }
        IngredientToken target = req.get(idx);
        for (int i = 0; i < inputs.size(); i++) {
            if (!used[i] && target.matches(inputs.get(i))) {
                used[i] = true;
                if (backtrackMatch(req, idx + 1, inputs, used)) {
                    return true;
                }
                used[i] = false;
            }
        }
        return false;
    }
}
