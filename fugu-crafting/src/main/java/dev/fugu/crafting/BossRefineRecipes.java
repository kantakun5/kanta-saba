package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.Plugin;

/**
 * 精錬残滓の作業台レシピ登録（B-268 §2）。
 *
 * <p>「対応ベース素材 1 + 石炭 1 → 精錬残滓 1」の shapeless 受け皿レシピ 9 種を常時登録する
 * （config ゲートなし・MINER Lv1 から利用可能）。実際の成否は {@link BossRefineCraftListener} が
 * 生残滓の PDC（{@code residue_id}）で厳密に判定し、素の通常素材だけでは結果を出さない。</p>
 */
final class BossRefineRecipes {
    private BossRefineRecipes() {}

    static List<BossRefineCatalog.RecipeDescriptor> descriptors() {
        return BossRefineCatalog.descriptors();
    }

    static List<NamespacedKey> register(Plugin plugin) {
        if (plugin == null) {
            return List.of();
        }
        ArrayList<NamespacedKey> keys = new ArrayList<>();
        for (BossRefineCatalog.RefineDefinition definition : BossRefineCatalog.all()) {
            NamespacedKey key = new NamespacedKey(plugin, definition.recipeKeyName());
            ShapelessRecipe recipe =
                    new ShapelessRecipe(key, BossRefineItems.createRefined(definition));
            recipe.addIngredient(
                    new RecipeChoice.MaterialChoice(
                            List.of(Material.valueOf(definition.baseMaterialName()))));
            recipe.addIngredient(
                    new RecipeChoice.MaterialChoice(List.of(Material.COAL)));
            Bukkit.addRecipe(recipe);
            keys.add(key);
        }
        return List.copyOf(keys);
    }

    static void unregister(List<NamespacedKey> keys) {
        if (keys == null) {
            return;
        }
        for (NamespacedKey key : keys) {
            if (key == null) {
                continue;
            }
            try {
                Bukkit.removeRecipe(key);
            } catch (RuntimeException ignored) {
                // Server may already be tearing recipes down.
            }
        }
    }

    static boolean isRefineRecipeKey(NamespacedKey key) {
        return definitionForRecipeKey(key).isPresent();
    }

    static Optional<BossRefineCatalog.RefineDefinition> definitionForRecipeKey(NamespacedKey key) {
        if (key == null) {
            return Optional.empty();
        }
        return BossRefineCatalog.byRecipeKeyName(key.getKey());
    }
}
