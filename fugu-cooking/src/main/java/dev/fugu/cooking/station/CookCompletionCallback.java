package dev.fugu.cooking.station;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.items.CookingItems;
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
        /** Legacy aged-cheese completion (kept for backward compatibility). */
        AGED_CHEESE,
        /** B-253 cauldron ingredient-crafting completion (fresh cream, butter, miso, etc.). */
        CAULDRON_SUB_RECIPE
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
            if (kind == OutcomeKind.CAULDRON_SUB_RECIPE) {
                return subRecipeIngredient().map(IngredientId::id).orElse("cauldron_sub_recipe");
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
            if (kind == OutcomeKind.CAULDRON_SUB_RECIPE) {
                return subRecipeIngredient().map(IngredientId::displayName).orElse("食材");
            }
            return "熟成チーズ";
        }

        private java.util.Optional<IngredientId> subRecipeIngredient() {
            try {
                return CookingItems.readIngredientId(resultItem);
            } catch (RuntimeException ignored) {
                return java.util.Optional.empty();
            }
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
