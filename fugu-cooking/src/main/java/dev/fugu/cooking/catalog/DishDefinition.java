package dev.fugu.cooking.catalog;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Definition of one of the 30 standard dishes. */
public record DishDefinition(
        String id,
        String displayName,
        DishCategory category,
        DishStation preferredStation,
        List<IngredientToken> ingredients,
        List<BuffSpec> buffs,
        int baseDurationSeconds,
        boolean satiety,
        Set<String> preferredFishIds) {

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
    }

    public boolean isFeastPlatter() {
        return category == DishCategory.FEAST_PLATTER;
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
