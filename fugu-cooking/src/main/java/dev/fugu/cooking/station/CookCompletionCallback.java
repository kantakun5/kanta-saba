package dev.fugu.cooking.station;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.SeasoningType;
import java.util.List;
import java.util.Objects;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Decoupled callback invoked by cooking stations when a dish completes or an empty station
 * requests the recipe book GUI.
 */
@FunctionalInterface
public interface CookCompletionCallback {
    enum OutcomeKind {
        STANDARD_DISH,
        AI_CUSTOM,
        AGED_CHEESE
    }

    record CookOutcome(
            OutcomeKind kind,
            Player player,
            DishStation station,
            int stars,
            int servings,
            ItemStack resultItem,
            DishDefinition standardDish,
            AiRecipeRecord aiRecipe,
            FishBonusLogic.FishEvaluation fishEvaluation,
            boolean preferredStationMatched,
            int minigameSuccesses,
            List<SeasoningType> seasonings,
            boolean bizarre) {

        public CookOutcome {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(station, "station");
            stars = Math.max(1, Math.min(3, stars));
            servings = Math.max(1, servings);
            Objects.requireNonNull(resultItem, "resultItem");
            fishEvaluation = fishEvaluation == null ? FishBonusLogic.FishEvaluation.NONE : fishEvaluation;
            seasonings = seasonings == null ? List.of() : List.copyOf(seasonings);
        }

        public String dishId() {
            if (kind == OutcomeKind.STANDARD_DISH && standardDish != null) {
                return standardDish.id();
            }
            if (kind == OutcomeKind.AI_CUSTOM && aiRecipe != null) {
                return aiRecipe.comboHash();
            }
            return "aged_cheese";
        }

        public String displayName() {
            if (kind == OutcomeKind.STANDARD_DISH && standardDish != null) {
                return standardDish.displayName();
            }
            if (kind == OutcomeKind.AI_CUSTOM && aiRecipe != null) {
                return aiRecipe.displayName();
            }
            return "熟成チーズ";
        }
    }

    void onCookComplete(CookOutcome outcome);

    /**
     * Invoked when a player right-clicks an empty cooking station with an empty hand or non-ingredient.
     *
     * @return {@code true} if a GUI was opened, {@code false} to display a fallback hint.
     */
    default boolean onOpenRecipeBook(Player player, DishStation station) {
        return false;
    }
}
