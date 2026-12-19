package dev.fugu.cooking.catalog;

import dev.fugu.api.combat.BossPrepService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Definition of one dish. The 40 standard dishes carry an empty {@link #bossPrep()}
 * map (unchanged behaviour); the four B-251 boss dishes carry their off-boss
 * effects as {@code BossPrepService.Kind -> value} pairs applied on consume.
 */
public record DishDefinition(
        String id,
        String displayName,
        DishCategory category,
        DishStation preferredStation,
        List<IngredientToken> ingredients,
        List<BuffSpec> buffs,
        int baseDurationSeconds,
        boolean satiety,
        Set<String> preferredFishIds,
        Map<BossPrepService.Kind, Double> bossPrep) {

    public DishDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(preferredStation, "preferredStation");
        ingredients = List.copyOf(Objects.requireNonNull(ingredients, "ingredients"));
        buffs = List.copyOf(Objects.requireNonNull(buffs, "buffs"));
        preferredFishIds = preferredFishIds == null ? Set.of() : Set.copyOf(preferredFishIds);
        if (baseDurationSeconds <= 0) {
            throw new IllegalArgumentException("baseDurationSeconds must be positive");
        }
        if (bossPrep == null || bossPrep.isEmpty()) {
            bossPrep = Map.of();
        } else {
            Map<BossPrepService.Kind, Double> copy = new LinkedHashMap<>();
            for (Map.Entry<BossPrepService.Kind, Double> entry : bossPrep.entrySet()) {
                BossPrepService.Kind kind = Objects.requireNonNull(entry.getKey(), "bossPrep kind");
                Double value = Objects.requireNonNull(entry.getValue(), "bossPrep value");
                if (kind.family() != BossPrepService.Family.DISH) {
                    throw new IllegalArgumentException("bossPrep kind must belong to DISH family: " + kind);
                }
                if (Double.isNaN(value) || Double.isInfinite(value) || value < 0.0 || value > 1.0) {
                    throw new IllegalArgumentException("bossPrep value must be 0..1: " + kind + "=" + value);
                }
                copy.put(kind, value);
            }
            bossPrep = Map.copyOf(copy);
        }
    }

    /** Backwards-compatible constructor for the 40 standard dishes (no boss-prep effects). */
    public DishDefinition(
            String id,
            String displayName,
            DishCategory category,
            DishStation preferredStation,
            List<IngredientToken> ingredients,
            List<BuffSpec> buffs,
            int baseDurationSeconds,
            boolean satiety,
            Set<String> preferredFishIds) {
        this(id, displayName, category, preferredStation, ingredients, buffs,
                baseDurationSeconds, satiety, preferredFishIds, Map.of());
    }

    public boolean isFeastPlatter() {
        return category == DishCategory.FEAST_PLATTER;
    }

    /** B-251 boss dish （覇王の饗宴）: category is {@link DishCategory#BOSS_FEAST} and boss-prep effects are present. */
    public boolean isBossDish() {
        return category == DishCategory.BOSS_FEAST && !bossPrep.isEmpty();
    }

    public String itemModelId() {
        return "dish_" + id;
    }

    /**
     * Resolves the 3D feast display model ID based on remaining servings ratio:
     * {@code > 66%} -> {@code full}, {@code > 33%} -> {@code mid}, {@code <= 33%} -> {@code low}.
     */
    public String feastModelId(int servingsLeft, int maxServings) {
        int max = Math.max(1, maxServings);
        int left = Math.max(0, servingsLeft);
        int pct = (left * 100) / max;
        String stage = pct > 66 ? "full" : (pct > 33 ? "mid" : "low");
        return "feast_" + id + "_" + stage;
    }
}
