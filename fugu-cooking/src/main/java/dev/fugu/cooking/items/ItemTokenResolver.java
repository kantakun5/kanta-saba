package dev.fugu.cooking.items;

import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.core.CookingKeys;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Extracts canonical {@link IngredientToken} and optional B-184 {@link FishBonusLogic.FishInput}
 * from {@link ItemStack} inputs while rejecting cooked dishes, utensils, seeds, and non-cookable items.
 */
public final class ItemTokenResolver {
    public record ResolvedItem(
            IngredientToken token,
            Optional<FishBonusLogic.FishInput> fishInput,
            String catcherName,
            boolean bizarreMaterial) {}

    private static final Set<Material> COOKABLE_NON_EDIBLE_MATERIALS = EnumSet.of(
            Material.WHEAT,
            Material.EGG,
            Material.MILK_BUCKET,
            Material.SUGAR,
            Material.COCOA_BEANS,
            Material.BROWN_MUSHROOM,
            Material.RED_MUSHROOM,
            Material.KELP,
            Material.GLISTERING_MELON_SLICE,
            Material.CHORUS_FRUIT,
            Material.GOLDEN_APPLE,
            Material.ENCHANTED_GOLDEN_APPLE,
            Material.HONEY_BOTTLE,
            Material.BEETROOT,
            Material.PUMPKIN,
            Material.CAKE,
            Material.SUGAR_CANE,
            Material.NETHER_WART,
            Material.BAMBOO,
            Material.CRIMSON_FUNGUS,
            Material.WARPED_FUNGUS,
            Material.SNOWBALL,
            Material.INK_SAC,
            Material.GLOW_INK_SAC,
            Material.HONEYCOMB,
            Material.TURTLE_SCUTE,
            Material.PHANTOM_MEMBRANE,
            Material.BLAZE_POWDER,
            Material.GHAST_TEAR,
            Material.RABBIT_FOOT);

    private ItemTokenResolver() {}

    public static boolean isCauldronFluidTool(ItemStack stack) {
        return stack != null && isCauldronFluidToolMaterial(stack.getType());
    }

    public static boolean isCauldronFluidToolMaterial(Material type) {
        return type == Material.WATER_BUCKET
                || type == Material.BUCKET
                || type == Material.GLASS_BOTTLE;
    }

    public static boolean isRegisteredNonEdibleMaterial(Material mat) {
        return mat != null && COOKABLE_NON_EDIBLE_MATERIALS.contains(mat);
    }

    public static boolean isCookableInput(ItemStack stack) {
        return resolve(stack).isPresent();
    }

    public static Optional<IngredientToken> resolveToken(ItemStack stack) {
        return resolve(stack).map(ResolvedItem::token);
    }

    public static Optional<ResolvedItem> resolve(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.getType().isItem()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (meta != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (hasKey(pdc, CookingKeys.DISH_ID)
                    || hasKey(pdc, CookingKeys.AI_COMBO_HASH)
                    || hasKey(pdc, CookingKeys.UTENSIL_ID)
                    || hasKey(pdc, CookingKeys.SEED_ID)) {
                return Optional.empty();
            }
            if (pdc.has(CookingKeys.INGREDIENT_ID, PersistentDataType.STRING)) {
                String rawIng = pdc.get(CookingKeys.INGREDIENT_ID, PersistentDataType.STRING);
                return IngredientId.byId(rawIng)
                        .map(ing -> new ResolvedItem(
                                IngredientToken.ofIngredient(ing), Optional.empty(), "", false));
            }
            if (pdc.has(CookingKeys.SEASONING_ID, PersistentDataType.STRING)) {
                String rawSeasoning = pdc.get(CookingKeys.SEASONING_ID, PersistentDataType.STRING);
                return SeasoningType.byId(rawSeasoning)
                        .map(st -> new ResolvedItem(
                                IngredientToken.ofSeasoning(st), Optional.empty(), "", false));
            }
            Optional<FishingPdcReader.CaughtFishData> caught = FishingPdcReader.readCaughtFish(stack);
            if (caught.isPresent()) {
                FishingPdcReader.CaughtFishData data = caught.get();
                IngredientToken fishToken = IngredientToken.ofCustomFish(data.fishInput().fishId());
                return Optional.of(new ResolvedItem(
                        fishToken, Optional.of(data.fishInput()), data.catcherName(), false));
            }
        }

        Material mat = stack.getType();
        IngredientToken matToken = IngredientToken.ofMaterial(mat.name());
        boolean bizarre = AiRecipeRequest.isBizarreToken(matToken);
        if (bizarre || isEdibleMaterial(mat) || COOKABLE_NON_EDIBLE_MATERIALS.contains(mat)) {
            return Optional.of(new ResolvedItem(matToken, Optional.empty(), "", bizarre));
        }
        return Optional.empty();
    }

    private static boolean isEdibleMaterial(Material mat) {
        return mat.getDefaultData(DataComponentTypes.FOOD) != null;
    }

    private static boolean hasKey(PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        return pdc.has(key, PersistentDataType.STRING)
                || pdc.has(key, PersistentDataType.BYTE)
                || pdc.has(key, PersistentDataType.INTEGER);
    }
}
