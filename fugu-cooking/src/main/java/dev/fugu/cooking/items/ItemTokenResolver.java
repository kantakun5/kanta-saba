package dev.fugu.cooking.items;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.cooking.ai.AiRecipeRequest;
import dev.fugu.cooking.catalog.BossResidueTokens;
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
import org.bukkit.NamespacedKey;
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

    /** B-251: ボス残滓系の PDC キー（名前空間 {@code fugu_bosslife}）。材料として受けるのは精錬側のみ。 */
    private static final NamespacedKey KEY_BOSS_RESIDUE_ID =
            new NamespacedKey(BossResidueCatalog.PDC_NAMESPACE, BossResidueCatalog.PDC_RESIDUE_ID);
    private static final NamespacedKey KEY_BOSS_REFINED_ID =
            new NamespacedKey(BossResidueCatalog.PDC_NAMESPACE, BossResidueCatalog.PDC_REFINED_ID);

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

    /** アイテムの PDC {@code fugu_bosslife:residue_id}（生残滓 ID）を読む。無ければ空。 */
    public static Optional<String> readBossResidueId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        try {
            String v = stack.getItemMeta().getPersistentDataContainer()
                    .get(KEY_BOSS_RESIDUE_ID, PersistentDataType.STRING);
            return v == null || v.isBlank() ? Optional.empty() : Optional.of(v.strip());
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** アイテムの PDC {@code fugu_bosslife:refined_id}（精錬残滓 ID）を読む。無ければ空。 */
    public static Optional<String> readBossRefinedId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        try {
            String v = stack.getItemMeta().getPersistentDataContainer()
                    .get(KEY_BOSS_REFINED_ID, PersistentDataType.STRING);
            return v == null || v.isBlank() ? Optional.empty() : Optional.of(v.strip());
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * 精錬残滓アイテムのみを {@link IngredientToken.Kind#BOSS_REFINED_RESIDUE} トークンへ解決する
     * （計画書 §3.2.3）。生残滓（{@code residue_id} のみ）・PDC なしの同名 Material は
     * 対応しない（要求との一致は {@link BossResidueTokens#matches} で判定する）。
     */
    public static Optional<IngredientToken> resolveRefinedResidueToken(ItemStack stack) {
        return readBossRefinedId(stack).flatMap(BossResidueTokens::tokenForPdcRefinedId);
    }

    /** headless 安全なエア判定（Registry 初期化を避け、列挙値比較を優先する）。 */
    private static boolean isAirMaterialSafe(Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return type != null;
        }
        try {
            return type.isAir();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isItemMaterialSafe(Material type) {
        if (type == null || isAirMaterialSafe(type)) {
            return false;
        }
        try {
            return type.isItem();
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    public static Optional<ResolvedItem> resolve(ItemStack stack) {
        if (stack == null || !isItemMaterialSafe(stack.getType())) {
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
            // B-251 §3.2.3: 材料は精錬残滓のみ。PDC refined_id で判定し、生残滓（residue_idのみ）は拒否する。
            // 残滓PDCを持つが精錬でない/未知の場合は、Materialフォールバックへ倒さず空を返す。
            if (pdc.has(KEY_BOSS_REFINED_ID, PersistentDataType.STRING)) {
                String refinedId = pdc.get(KEY_BOSS_REFINED_ID, PersistentDataType.STRING);
                return BossResidueTokens.tokenForPdcRefinedId(refinedId)
                        .map(token -> new ResolvedItem(token, Optional.empty(), "", false));
            }
            if (pdc.has(KEY_BOSS_RESIDUE_ID, PersistentDataType.STRING)) {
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
        // B-304: バニラ魚素材（PUFFERFISH 含む）は食用データの有無にかかわらず
        // mat:PUFFERFISH 等へ確実に解決する（trial キーのみの練習トラフグも
        // 同経路で tag:ANY_FISH に適合する。fishInput は空なので希少魚ガードも掛からない）。
        boolean vanillaFish = mat == Material.COD || mat == Material.COOKED_COD
                || mat == Material.SALMON || mat == Material.COOKED_SALMON
                || mat == Material.TROPICAL_FISH || mat == Material.PUFFERFISH;
        if (bizarre || vanillaFish || isEdibleMaterial(mat) || COOKABLE_NON_EDIBLE_MATERIALS.contains(mat)) {
            return Optional.of(new ResolvedItem(matToken, Optional.empty(), "", bizarre));
        }
        return Optional.empty();
    }

    private static boolean isEdibleMaterial(Material mat) {
        try {
            return mat.getDefaultData(DataComponentTypes.FOOD) != null;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean hasKey(PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        return pdc.has(key, PersistentDataType.STRING)
                || pdc.has(key, PersistentDataType.BYTE)
                || pdc.has(key, PersistentDataType.INTEGER);
    }
}
