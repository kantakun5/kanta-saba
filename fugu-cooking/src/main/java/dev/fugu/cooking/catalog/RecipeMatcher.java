package dev.fugu.cooking.catalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Order-independent multiset recipe matcher.
 * Separates seasonings from main ingredients, matches tags ({@code tag:ANY_FISH}, {@code tag:ANY_BEEF},
 * {@code tag:ANY_MUSHROOM}), detects the {@code CAULDRON + MILK_BUCKET + rock_salt -> aged_cheese x2}
 * sub-recipe, and reports preferred-station match bonus.
 */
public final class RecipeMatcher {
    public enum MatchKind {
        STANDARD_DISH,
        AGED_CHEESE_SUB_RECIPE,
        AI_CUSTOM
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

        public boolean isAiCustom() {
            return kind == MatchKind.AI_CUSTOM;
        }
    }

    private static final IngredientToken MILK_TOKEN = IngredientToken.ofMaterial("MILK_BUCKET");
    private static final IngredientToken ROCK_SALT_TOKEN = IngredientToken.ofIngredient(IngredientId.ROCK_SALT);

    private RecipeMatcher() {}

    /** 既存 40 種のみを対象とする照合（ボス料理は解禁ゲート OFF として扱う。従来動作を完全維持）。 */
    public static MatchResult match(DishStation station, List<IngredientToken> rawTokens) {
        return match(station, rawTokens, false);
    }

    /**
     * @param bossDishesEnabled {@code boss-dishes.enabled}（既定 OFF）。ON のときのみ
     *        B-251 ボス料理 4 種を照合対象に含める。OFF のときボス料理の食材集合は
     *        従来どおり {@link MatchKind#AI_CUSTOM} に倒れる（定番 40 種とは衝突しない）。
     */
    public static MatchResult match(DishStation station, List<IngredientToken> rawTokens, boolean bossDishesEnabled) {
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

        if (cleanSeasonings.isEmpty() && isAgedCheeseSubRecipe(station, canonicalMains)) {
            return new MatchResult(
                    MatchKind.AGED_CHEESE_SUB_RECIPE, Optional.empty(), true, canonicalMains, cleanSeasonings);
        }

        // P1-1: standard dishes require a strict preferred-station match. A multiset
        // match on any other station is an AI custom recipe, never STANDARD_DISH.
        DishDefinition bestMatch = null;
        for (DishDefinition candidate : DishCatalog.visibleDishes(bossDishesEnabled)) {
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

    public static boolean isAgedCheeseSubRecipe(DishStation station, List<IngredientToken> mains) {
        if (station != DishStation.CAULDRON || mains == null || mains.size() != 2) {
            return false;
        }
        boolean hasMilk = false;
        boolean hasSalt = false;
        for (IngredientToken t : mains) {
            if (MILK_TOKEN.equals(t)) {
                hasMilk = true;
            } else if (ROCK_SALT_TOKEN.equals(t)) {
                hasSalt = true;
            }
        }
        return hasMilk && hasSalt;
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
