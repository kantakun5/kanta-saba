package dev.fugu.cooking.ai;

import java.util.List;
import java.util.Objects;

/** Response payload for the "AI Chef Consultation" feature in /cook. */
public record AiChefSuggestion(
        String title,
        String advice,
        List<String> recommendedIngredients,
        String targetDishId,
        boolean fromAi) {

    public AiChefSuggestion {
        title = Objects.requireNonNullElse(title, "シェフの提案");
        advice = Objects.requireNonNullElse(advice, "");
        recommendedIngredients = recommendedIngredients == null ? List.of() : List.copyOf(recommendedIngredients);
        targetDishId = Objects.requireNonNullElse(targetDishId, "");
    }
}
