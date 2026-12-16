package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.Plugin;

/**
 * 王殺しの道具の作業台レシピ登録（B-251）。
 *
 * <p>受け皿レシピは「精錬残滓のベース素材候補 + 鉄インゴット」の shapeless とし、
 * 実際の成否は {@link BossToolCraftListener} が PDC（{@code refined_id}）で厳密に判定する。
 * これにより精錬残滓の生成経路が未実装でも判定ロジックが先行でき、素の鉄インゴットだけでは
 * 結果アイテムが出ない。</p>
 */
final class BossToolRecipes {
    private BossToolRecipes() {}

    static List<BossToolCatalog.RecipeDescriptor> descriptorsFor(BossToolConfig config) {
        if (config == null || !config.enabled()) {
            return List.of();
        }
        return BossToolCatalog.descriptors();
    }

    static List<NamespacedKey> register(Plugin plugin, BossToolConfig config) {
        if (plugin == null || config == null || !config.enabled()) {
            return List.of();
        }
        List<Material> refinedBases =
                BossToolCatalog.REFINED_BASE_MATERIAL_NAMES.stream().map(Material::valueOf).toList();
        ArrayList<NamespacedKey> keys = new ArrayList<>();
        for (BossToolCatalog.RecipeDescriptor descriptor : descriptorsFor(config)) {
            BossToolCatalog.byId(descriptor.toolId())
                    .ifPresent(
                            definition -> {
                                NamespacedKey key = new NamespacedKey(plugin, definition.id());
                                ShapelessRecipe recipe =
                                        new ShapelessRecipe(key, BossToolItems.createTool(definition));
                                recipe.addIngredient(new RecipeChoice.MaterialChoice(refinedBases));
                                recipe.addIngredient(
                                        new RecipeChoice.MaterialChoice(
                                                List.of(Material.valueOf(descriptor.commonMaterialName()))));
                                Bukkit.addRecipe(recipe);
                                keys.add(key);
                            });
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

    static boolean isBossRecipeKey(NamespacedKey key) {
        if (key == null) {
            return false;
        }
        return BossToolCatalog.ID_WHETSTONE.equals(key.getKey())
                || BossToolCatalog.ID_REINFORCE.equals(key.getKey());
    }
}
