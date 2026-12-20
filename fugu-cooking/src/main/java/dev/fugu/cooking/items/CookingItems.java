package dev.fugu.cooking.items;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.api.plaza.AdventurePlazaConstants;
import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.buff.BossDishPrepApplier;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.DishCategory;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.CookingKeys;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.FoodProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Paper 26.2 compliant ItemStack builders and PDC readers for dishes, ingredients, seeds,
 * seasonings, skillets, and 3D display models.
 */
public final class CookingItems {
    public record StoredDishMeta(
            String dishId,
            String displayName,
            int stars,
            int servings,
            String chefUuid,
            String chefName,
            boolean feastTable,
            String aiComboHash,
            String aiVessel,
            String aiComment,
            boolean bizarre,
            String fishCredit,
            String fishHabitat,
            List<BuffSpec> buffs,
            boolean satiety) {

        public boolean isAiDish() {
            return !aiComboHash.isEmpty();
        }
    }

    private static final NamespacedKey KEY_DISH_BUFFS = NamespacedKey.fromString(CookingKeys.NAMESPACE + ":dish_buffs");
    private static final NamespacedKey KEY_DISH_SATIETY = NamespacedKey.fromString(CookingKeys.NAMESPACE + ":dish_satiety");
    private static final NamespacedKey KEY_AI_COMMENT = NamespacedKey.fromString(CookingKeys.NAMESPACE + ":ai_comment");
    private static final NamespacedKey KEY_DISH_BIZARRE = NamespacedKey.fromString(CookingKeys.NAMESPACE + ":dish_bizarre");
    private static final NamespacedKey KEY_DISPLAY_NAME = NamespacedKey.fromString(CookingKeys.NAMESPACE + ":display_name");

    /**
     * B-251: ボス料理アイテムの保護マーカー（計画書 §3.2.1「加工品も取引不可・売却0C」）。
     * 名前空間は {@code fugu_bosslife}（{@link BossResidueCatalog#PDC_NAMESPACE}）を直接使い、
     * 中央ソウルバインドガード（同名前空間を保護対象とする）に拾わせる。キー名はここに集約する。
     */
    public static final String BOSS_PREP_ITEM_KEY_NAME = "boss_prep_item";
    public static final NamespacedKey KEY_BOSS_PREP_ITEM =
            NamespacedKey.fromString(BossResidueCatalog.PDC_NAMESPACE + ":" + BOSS_PREP_ITEM_KEY_NAME);

    /** B-304: 練習キット品マーカー（{@code fugu:trial_kit_item}=Byte 1）。正本は {@link AdventurePlazaConstants}。 */
    public static final NamespacedKey KEY_TRIAL_KIT_ITEM =
            NamespacedKey.fromString(AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY);

    private static final Map<String, String> EFFECT_JP_NAMES = Map.ofEntries(
            Map.entry("STRENGTH", "攻撃力上昇"),
            Map.entry("RESISTANCE", "ダメージ軽減"),
            Map.entry("HASTE", "採掘速度上昇"),
            Map.entry("SPEED", "移動速度上昇"),
            Map.entry("LUCK", "幸運"),
            Map.entry("HEALTH_BOOST", "体力増強"),
            Map.entry("ABSORPTION", "衝撃吸収"),
            Map.entry("REGENERATION", "再生能力"),
            Map.entry("JUMP_BOOST", "跳躍力上昇"),
            Map.entry("FIRE_RESISTANCE", "火炎耐性"),
            Map.entry("WATER_BREATHING", "水中呼吸"),
            Map.entry("NIGHT_VISION", "暗視"),
            Map.entry("SLOW_FALLING", "落下速度低下"),
            Map.entry("NAUSEA", "吐き気"),
            Map.entry("HUNGER", "空腹"),
            Map.entry("SLOWNESS", "移動速度低下"),
            Map.entry("GLOWING", "発光"),
            Map.entry("BLINDNESS", "盲目"),
            Map.entry("WEAKNESS", "弱体化"));

    private CookingItems() {}

    public static ItemStack createStandardDish(
            DishDefinition dish,
            int stars,
            int servings,
            UUID chefUuid,
            String chefName,
            FishBonusLogic.FishEvaluation fishEval,
            List<BuffSpec> finalBuffs,
            boolean hasSatiety) {
        Objects.requireNonNull(dish, "dish");
        int clampedStars = clampStars(stars);
        boolean feastTable = dish.isFeastPlatter() || clampedStars >= 3;
        int clampedServings = feastTable ? Math.max(1, Math.min(8, servings)) : 1;
        Material base = baseMaterialForCategory(dish.category());
        return buildDishItem(
                base,
                dish.id(),
                dish.displayName(),
                dish.category().displayName(),
                dishItemModelId(dish),
                clampedStars,
                clampedServings,
                chefUuid,
                chefName,
                feastTable,
                "",
                "",
                "",
                false,
                fishEval,
                finalBuffs,
                hasSatiety,
                dish.bossPrep());
    }

    public static ItemStack createAiDish(
            AiRecipeRecord record,
            int stars,
            int servings,
            UUID chefUuid,
            String chefName,
            FishBonusLogic.FishEvaluation fishEval,
            List<BuffSpec> finalBuffs,
            boolean hasSatiety) {
        Objects.requireNonNull(record, "record");
        int clampedStars = clampStars(stars);
        boolean bizarre = record.bizarre();
        boolean feastTable = !bizarre && (record.vessel() == AiVesselType.PLATTER || clampedStars >= 3);
        int clampedServings = feastTable ? Math.max(1, Math.min(8, servings)) : 1;
        Material base = baseMaterialForVessel(record.vessel(), bizarre);
        String subtitle = bizarre ? "AI珍味" : "AI創作・" + record.vessel().displayName();
        return buildDishItem(
                base,
                record.comboHash(),
                record.displayName(),
                subtitle,
                record.vessel().modelId(),
                clampedStars,
                clampedServings,
                chefUuid,
                chefName,
                feastTable,
                record.comboHash(),
                record.vessel().id(),
                record.comment(),
                bizarre,
                fishEval,
                finalBuffs,
                hasSatiety,
                Map.of());
    }

    private static ItemStack buildDishItem(
            Material baseMaterial,
            String dishId,
            String displayName,
            String categoryLabel,
            String modelId,
            int stars,
            int servings,
            UUID chefUuid,
            String chefName,
            boolean feastTable,
            String aiComboHash,
            String aiVessel,
            String aiComment,
            boolean bizarre,
            FishBonusLogic.FishEvaluation fishEval,
            List<BuffSpec> finalBuffs,
            boolean hasSatiety,
            Map<BossPrepService.Kind, Double> bossPrep) {
        ItemStack stack = new ItemStack(baseMaterial, 1);
        ItemMeta meta = stack.getItemMeta();
        String safeChefUuid = chefUuid == null ? "" : chefUuid.toString();
        String safeChefName = (chefName == null || chefName.isBlank()) ? "" : chefName.strip();
        String fishCredit = fishEval == null ? "" : Objects.requireNonNullElse(fishEval.fishCredit(), "");
        String fishHabitat = fishEval == null ? "" : Objects.requireNonNullElse(fishEval.habitatTag(), "");
        List<BuffSpec> safeBuffs = finalBuffs == null ? List.of() : List.copyOf(finalBuffs);
        boolean effectiveSatiety = !bizarre && (hasSatiety || safeBuffs.stream().anyMatch(BuffSpec::satiety));

        if (meta != null) {
            // B-251: ボス料理はリソースパックにモデルが無いため item_model を付けない
            // （{@code modelId} が null の場合はベース素材のバニラ見た目へフォールバック）。
            if (modelId != null && !modelId.isBlank()) {
                meta.setItemModel(CookingKeys.modelKey(modelId));
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);

            NamedTextColor titleColor = bizarre
                    ? NamedTextColor.DARK_PURPLE
                    : (stars >= 3 ? NamedTextColor.GOLD : (stars == 2 ? NamedTextColor.YELLOW : NamedTextColor.WHITE));
            meta.displayName(Component.text(displayName + " " + starGlyphs(stars), titleColor)
                    .decoration(TextDecoration.ITALIC, false));

            List<Component> lore = new ArrayList<>();
            lore.add(Component.text(starBar(stars) + "  [" + categoryLabel + "]", NamedTextColor.GOLD)
                    .decoration(TextDecoration.ITALIC, false));
            if (!safeChefName.isEmpty()) {
                lore.add(Component.text(safeChefName + " 作", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (!fishCredit.isEmpty()) {
                String habLabel = switch (fishHabitat) {
                    case "NETHER_LAVA" -> " [溶岩魚]";
                    case "END" -> " [エンド魚]";
                    case "LEGENDARY" -> " [伝説魚]";
                    default -> "";
                };
                lore.add(Component.text("釣獲: " + fishCredit + habLabel, NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (aiComment != null && !aiComment.isBlank()) {
                lore.add(Component.text("「" + aiComment.strip() + "」", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false));
            }
            for (BuffSpec buff : safeBuffs) {
                if (!buff.hasPotionEffect()) {
                    continue;
                }
                lore.add(Component.text("効果: " + formatBuffLine(buff), bizarre ? NamedTextColor.RED : NamedTextColor.GREEN)
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (effectiveSatiety) {
                lore.add(Component.text("特性: 腹持ち (空腹減少 50% 軽減)", NamedTextColor.YELLOW)
                        .decoration(TextDecoration.ITALIC, false));
            }
            String bossPrepLine = BossDishPrepApplier.formatBossPrep(bossPrep);
            if (!bossPrepLine.isEmpty()) {
                lore.add(Component.text("対ボス効果 (10分): " + bossPrepLine, NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
            }
            if (feastTable) {
                lore.add(Component.text("スニーク+右クリックで食卓設置 (全" + servings + "人前)", NamedTextColor.GOLD)
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);

            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(CookingKeys.DISH_ID, PersistentDataType.STRING, dishId);
            pdc.set(CookingKeys.STARS, PersistentDataType.INTEGER, stars);
            pdc.set(CookingKeys.SERVINGS, PersistentDataType.INTEGER, servings);
            pdc.set(CookingKeys.CHEF_UUID, PersistentDataType.STRING, safeChefUuid);
            pdc.set(CookingKeys.CHEF_NAME, PersistentDataType.STRING, safeChefName);
            pdc.set(CookingKeys.FEAST_TABLE, PersistentDataType.BYTE, feastTable ? (byte) 1 : (byte) 0);
            pdc.set(KEY_DISPLAY_NAME, PersistentDataType.STRING, displayName);
            if (!aiComboHash.isEmpty()) {
                pdc.set(CookingKeys.AI_COMBO_HASH, PersistentDataType.STRING, aiComboHash);
            }
            if (!aiVessel.isEmpty()) {
                pdc.set(CookingKeys.AI_VESSEL, PersistentDataType.STRING, aiVessel);
            }
            if (aiComment != null && !aiComment.isBlank()) {
                pdc.set(KEY_AI_COMMENT, PersistentDataType.STRING, aiComment.strip());
            }
            pdc.set(KEY_DISH_BIZARRE, PersistentDataType.BYTE, bizarre ? (byte) 1 : (byte) 0);
            if (!fishCredit.isEmpty()) {
                pdc.set(CookingKeys.FISH_CREDIT, PersistentDataType.STRING, fishCredit);
            }
            if (!fishHabitat.isEmpty()) {
                pdc.set(CookingKeys.FISH_HABITAT, PersistentDataType.STRING, fishHabitat);
            }
            pdc.set(KEY_DISH_BUFFS, PersistentDataType.STRING, encodeBuffs(safeBuffs));
            pdc.set(KEY_DISH_SATIETY, PersistentDataType.BYTE, effectiveSatiety ? (byte) 1 : (byte) 0);
            // B-251: ボス料理の生成アイテムにのみ保護マーカーを付ける（既存40種・AI料理には付けない）。
            applyBossPrepMarker(pdc, bossPrep);

            stack.setItemMeta(meta);
        }

        int nutrition = bizarre ? 2 : (stars >= 3 ? 10 : (effectiveSatiety ? 8 : 6));
        float saturation = bizarre ? 1.0f : (stars >= 3 ? 12.0f : (effectiveSatiety ? 8.0f : 6.0f));
        stack.unsetData(DataComponentTypes.USE_REMAINDER);
        stack.setData(DataComponentTypes.CONSUMABLE, Consumable.consumable().build());
        stack.setData(
                DataComponentTypes.FOOD,
                FoodProperties.food()
                        .nutrition(nutrition)
                        .saturation(saturation)
                        .canAlwaysEat(true)
                        .build());
        return stack;
    }

    public static ItemStack createIngredient(IngredientId id, int amount) {
        Objects.requireNonNull(id, "id");
        int safeAmount = Math.max(1, Math.min(64, amount));
        Material base = switch (id) {
            case RICE -> Material.WHEAT;
            case DASHI_KOMBU -> Material.KELP;
            case TRUFFLE -> Material.BROWN_MUSHROOM;
            case HERB -> Material.FERN;
            // B-253: semantically close vanilla fallbacks (custom item_model overrides visuals).
            case SWEET_POTATO -> Material.POTATO;
            case CHICKEN_THIGH -> Material.CHICKEN;
            case PORK_BELLY -> Material.PORKCHOP;
            case BEEF_TENDERLOIN -> Material.BEEF;
            case LAMB_CHOP -> Material.MUTTON;
            case SQUID_MEAT, OCTOPUS, SHRIMP, SCALLOP, CLAM, CRAB -> Material.COD;
            case SPINACH -> Material.FERN;
            case BURDOCK -> Material.STICK;
            case BAMBOO_SHOOT -> Material.BAMBOO;
            case SHIITAKE -> Material.BROWN_MUSHROOM;
            case ENOKI -> Material.BROWN_MUSHROOM;
            case MATSUTAKE -> Material.RED_MUSHROOM;
            case STRAWBERRY -> Material.SWEET_BERRIES;
            case FLOUR -> Material.SUGAR;
            case PANKO -> Material.BREAD;
            case SESAME -> Material.WHEAT_SEEDS;
            default -> Material.PAPER;
        };
        ItemStack stack = new ItemStack(base, safeAmount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(CookingKeys.modelKey(id.modelId()));
            meta.displayName(Component.text(id.displayName(), NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text("グルメ調理用食材", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("大釜や鉄フライパンへ投入して調理", NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer().set(CookingKeys.INGREDIENT_ID, PersistentDataType.STRING, id.id());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static ItemStack createSeed(CropType crop, int amount) {
        Objects.requireNonNull(crop, "crop");
        int safeAmount = Math.max(1, Math.min(64, amount));
        ItemStack stack = new ItemStack(Material.WHEAT_SEEDS, safeAmount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(CookingKeys.modelKey(crop.seedModelId()));
            meta.displayName(Component.text(crop.seedDisplayName(), NamedTextColor.GREEN)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text("耕地の上面へ右クリックで植える", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("収穫素材: " + crop.harvestIngredient().displayName(), NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer().set(CookingKeys.SEED_ID, PersistentDataType.STRING, crop.id());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static ItemStack createSeasoning(SeasoningType type, int amount) {
        Objects.requireNonNull(type, "type");
        int safeAmount = Math.max(1, Math.min(64, amount));
        ItemStack stack = new ItemStack(Material.PAPER, safeAmount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(CookingKeys.modelKey(type.modelId()));
            NamedTextColor color = type == SeasoningType.GOLD_LEAF ? NamedTextColor.GOLD : NamedTextColor.YELLOW;
            meta.displayName(Component.text(type.displayName(), color).decoration(TextDecoration.ITALIC, false));
            String effectDesc = type.forceThreeStars()
                    ? "仕上げに入れると品質 ★★★ 確定"
                    : (type.durationBonusPercent() > 0
                            ? "品質 +" + type.qualityBonus() + " / バフ時間 +" + type.durationBonusPercent() + "%"
                            : "品質 +" + type.qualityBonus());
            meta.lore(List.of(
                    Component.text("調理用隠し味スパイス", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text(effectDesc, NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer().set(CookingKeys.SEASONING_ID, PersistentDataType.STRING, type.id());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static ItemStack createIronSkillet(int amount) {
        return createUtensil(UtensilType.IRON_SKILLET, 1);
    }

    /**
     * Creates one placeable utensil (B-185 v2: all 5 types). Utensils never stack
     * ({@code maxStackSize=1}) and carry their {@link UtensilType#id()} in
     * {@code CookingKeys.UTENSIL_ID} so {@code ItemTokenResolver} rejects them as ingredients.
     * The {@code amount} argument is accepted for call-site symmetry; the stack is always 1.
     */
    public static ItemStack createUtensil(UtensilType type, int amount) {
        Objects.requireNonNull(type, "type");
        ItemStack stack = new ItemStack(Material.PAPER, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(CookingKeys.modelKey(type.idleModelId()));
            meta.setMaxStackSize(1);
            meta.displayName(Component.text(type.displayName(), NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                    Component.text(placementHint(type), NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text(utensilFlavor(type), NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false),
                    Component.text("対応器具: " + type.station().displayName(), NamedTextColor.DARK_GRAY)
                            .decoration(TextDecoration.ITALIC, false)));
            meta.getPersistentDataContainer().set(CookingKeys.UTENSIL_ID, PersistentDataType.STRING, type.id());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static String placementHint(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "焚き火の上に右クリックで設置";
            case CUTTING_BOARD, STONE_OVEN, CAFE_COUNTER, SMOKER_HEARTH ->
                    "固体ブロックの上面に右クリックで設置";
        };
    }

    private static String utensilFlavor(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "視点を上に振って豪快フランベ調理！";
            case CUTTING_BOARD -> "リズム切りで丁寧に下ごしらえ！";
            case STONE_OVEN -> "黄金の焼き色帯で取り出す石窯焼き！";
            case CAFE_COUNTER -> "シェイク→クリーム→仕上げの3段階盛り付け！";
            case SMOKER_HEARTH -> "120秒から回収可・360秒で★3確定の燻製器！";
        };
    }

    public static ItemStack createDisplayModelItem(String modelId) {
        Objects.requireNonNull(modelId, "modelId");
        ItemStack stack = new ItemStack(Material.PAPER, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(CookingKeys.modelKey(modelId));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /**
     * 生成PDCへボス料理保護マーカー（{@code fugu_bosslife:boss_prep_item}=Byte 1）を付ける。
     * 判定は {@code bossPrep} の有無のみ（ボス料理の生成経路は全て本メソッドを通る）。
     *
     * @return マーカーを付けた場合は {@code true}
     */
    public static boolean applyBossPrepMarker(
            PersistentDataContainer pdc, Map<BossPrepService.Kind, Double> bossPrep) {
        if (pdc == null || !shouldMarkBossPrep(bossPrep)) {
            return false;
        }
        pdc.set(KEY_BOSS_PREP_ITEM, PersistentDataType.BYTE, (byte) 1);
        return true;
    }

    /**
     * 料理アイテムへ {@code item_model} を付けるべきか。
     * ボス料理4種はリソースパックにモデル/テクスチャ/items定義が無いため付けず、
     * ベース素材のバニラ見た目へフォールバックさせる（欠損モデル表示の回避）。
     * 定番40種・AI創作料理は従来どおり付ける。
     */
    public static boolean shouldApplyDishItemModel(DishDefinition dish) {
        return dish != null && !dish.isBossDish();
    }

    /** 料理アイテム生成時に渡すモデルID。ボス料理は {@code null}（item_modelなし）、それ以外は従来ID。 */
    public static String dishItemModelId(DishDefinition dish) {
        return shouldApplyDishItemModel(dish) ? dish.itemModelId() : null;
    }

    /** 保護マーカーを付けるべき料理か（ボス料理 = bossPrep 非空）。 */
    public static boolean shouldMarkBossPrep(Map<BossPrepService.Kind, Double> bossPrep) {
        return bossPrep != null && !bossPrep.isEmpty();
    }

    // ---- B-304 練習キット（trial）マーカー伝播 ----

    /** PDC に {@code fugu:trial_kit_item} キーがあるか（値不問・存在のみ）。 */
    public static boolean hasTrialKitTagOnPdc(PersistentDataContainer pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            return pdc.has(KEY_TRIAL_KIT_ITEM);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** アイテムが練習キットマーカーを持つか（投入前の素材検査用）。 */
    public static boolean hasTrialKitTag(ItemStack item) {
        if (item == null) {
            return false;
        }
        try {
            Material type = item.getType();
            if (type == null || isAirType(type) || !item.hasItemMeta()) {
                return false;
            }
            ItemMeta meta = item.getItemMeta();
            return meta != null && hasTrialKitTagOnPdc(meta.getPersistentDataContainer());
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** PDC へ練習キットマーカー（Byte 1）を付ける。 */
    public static boolean applyTrialKitMarker(PersistentDataContainer pdc) {
        if (pdc == null) {
            return false;
        }
        pdc.set(KEY_TRIAL_KIT_ITEM, PersistentDataType.BYTE, (byte) 1);
        return true;
    }

    /** 練習キット警告 Lore 行（非イタリック）。 */
    public static Component trialKitLoreComponent() {
        return Component.text(AdventurePlazaConstants.TRIAL_KIT_LORE_LINE, NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false);
    }

    /** Lore 一覧に練習キット行が既にあるか（§コード除去後に判定し二重付与を防ぐ）。 */
    public static boolean containsTrialKitLore(List<Component> lore) {
        if (lore == null || lore.isEmpty()) {
            return false;
        }
        String target = normalizeLoreLine(AdventurePlazaConstants.TRIAL_KIT_LORE_LINE);
        for (Component line : lore) {
            if (line == null) {
                continue;
            }
            String plain;
            try {
                plain = PlainTextComponentSerializer.plainText().serialize(line);
            } catch (RuntimeException ex) {
                continue;
            }
            if (normalizeLoreLine(plain).contains(target)) {
                return true;
            }
        }
        return false;
    }

    static String normalizeLoreLine(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("§[0-9A-Fa-fK-Ok-oRr]", "").strip();
    }

    /**
     * 完成品へ練習キットマーカー（PDC Byte 1＋警告 Lore）をスタンプする。
     * Lore は重複付与しない（既にあれば PDC のみ確実に付ける）。
     *
     * @return スタンプできたか
     */
    public static boolean applyTrialKitMarker(ItemStack item) {
        if (item == null) {
            return false;
        }
        try {
            Material type = item.getType();
            if (type == null || isAirType(type)) {
                return false;
            }
            ItemMeta meta = item.getItemMeta();
            if (meta == null) {
                return false;
            }
            applyTrialKitMarker(meta.getPersistentDataContainer());
            List<Component> lore = meta.lore();
            List<Component> updated = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            if (!containsTrialKitLore(updated)) {
                updated.add(trialKitLoreComponent());
            }
            meta.lore(updated);
            item.setItemMeta(meta);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** {@code trialIngredientUsed} のときだけ完成品へマーカーを伝播する。 */
    public static void stampTrialKitIfNeeded(ItemStack item, boolean trialIngredientUsed) {
        if (trialIngredientUsed) {
            applyTrialKitMarker(item);
        }
    }

    /** headless 安全なエア判定（{@code Material.isAir()} の Registry 初期化を避ける）。 */
    static boolean isAirType(Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return type != null;
        }
        try {
            return type.isAir();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** 料理アイテムがボス料理保護マーカーを持つか。 */
    public static boolean hasBossPrepMarker(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return false;
        }
        try {
            ItemMeta meta = item.getItemMeta();
            if (meta == null) {
                return false;
            }
            Byte v = meta.getPersistentDataContainer().get(KEY_BOSS_PREP_ITEM, PersistentDataType.BYTE);
            return v != null && v == (byte) 1;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static Optional<StoredDishMeta> readDishMeta(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String dishId = readString(pdc, CookingKeys.DISH_ID);
        if (dishId.isEmpty()) {
            return Optional.empty();
        }
        int stars = clampStars(readInt(pdc, CookingKeys.STARS, 1));
        int servings = Math.max(1, Math.min(8, readInt(pdc, CookingKeys.SERVINGS, 1)));
        String chefUuid = readString(pdc, CookingKeys.CHEF_UUID);
        String chefName = readString(pdc, CookingKeys.CHEF_NAME);
        boolean feastTable = readByte(pdc, CookingKeys.FEAST_TABLE) == 1;
        String aiComboHash = readString(pdc, CookingKeys.AI_COMBO_HASH);
        String aiVessel = readString(pdc, CookingKeys.AI_VESSEL);
        String aiComment = readString(pdc, KEY_AI_COMMENT);
        boolean bizarre = readByte(pdc, KEY_DISH_BIZARRE) == 1;
        String fishCredit = readString(pdc, CookingKeys.FISH_CREDIT);
        String fishHabitat = readString(pdc, CookingKeys.FISH_HABITAT);
        String displayName = readString(pdc, KEY_DISPLAY_NAME);
        if (displayName.isEmpty()) {
            displayName = dishId;
        }
        List<BuffSpec> buffs = decodeBuffs(readString(pdc, KEY_DISH_BUFFS), bizarre);
        boolean satiety = !bizarre && (readByte(pdc, KEY_DISH_SATIETY) == 1
                || buffs.stream().anyMatch(BuffSpec::satiety));
        return Optional.of(new StoredDishMeta(
                dishId,
                displayName,
                stars,
                servings,
                chefUuid,
                chefName,
                feastTable,
                aiComboHash,
                aiVessel,
                aiComment,
                bizarre,
                fishCredit,
                fishHabitat,
                buffs,
                satiety));
    }

    public static Optional<IngredientId> readIngredientId(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        return IngredientId.byId(readString(meta.getPersistentDataContainer(), CookingKeys.INGREDIENT_ID));
    }

    public static Optional<CropType> readSeedCrop(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        return CropType.byId(readString(meta.getPersistentDataContainer(), CookingKeys.SEED_ID));
    }

    public static Optional<SeasoningType> readSeasoningType(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        return SeasoningType.byId(readString(meta.getPersistentDataContainer(), CookingKeys.SEASONING_ID));
    }

    public static Optional<UtensilType> readUtensilType(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        return UtensilType.byId(readString(meta.getPersistentDataContainer(), CookingKeys.UTENSIL_ID));
    }

    public static boolean isUtensil(ItemStack item) {
        return readUtensilType(item).isPresent();
    }

    public static boolean isUtensil(ItemStack item, UtensilType type) {
        return type != null && readUtensilType(item).filter(t -> t == type).isPresent();
    }

    public static boolean isIronSkillet(ItemStack item) {
        return readUtensilType(item).filter(t -> t == UtensilType.IRON_SKILLET).isPresent();
    }

    /** B-240: explicit custom visual key ({@code u_<16hex>}) or {@code ai:<hash>}; empty when absent. */
    public static String readVisualId(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return "";
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return "";
        }
        return readString(meta.getPersistentDataContainer(), CookingKeys.VISUAL_ID);
    }

    /** B-240: returns a copy of {@code stack} with {@code visual_id} set (blank removes the key). */
    public static ItemStack withVisualId(ItemStack stack, String visualId) {
        if (stack == null || stack.getType().isAir()) {
            return stack;
        }
        ItemStack copy = stack.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        String safe = visualId == null ? "" : visualId.strip();
        if (safe.isEmpty()) {
            meta.getPersistentDataContainer().remove(CookingKeys.VISUAL_ID);
        } else {
            meta.getPersistentDataContainer().set(CookingKeys.VISUAL_ID, PersistentDataType.STRING, safe);
        }
        copy.setItemMeta(meta);
        return copy;
    }

    /** B-240: returns a copy with {@code ai_combo_hash} set (blank removes the key). */
    public static ItemStack withAiComboHash(ItemStack stack, String comboHash) {
        if (stack == null || stack.getType().isAir()) {
            return stack;
        }
        ItemStack copy = stack.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        String safe = comboHash == null ? "" : comboHash.strip();
        if (safe.isEmpty()) {
            meta.getPersistentDataContainer().remove(CookingKeys.AI_COMBO_HASH);
        } else {
            meta.getPersistentDataContainer().set(CookingKeys.AI_COMBO_HASH, PersistentDataType.STRING, safe);
        }
        copy.setItemMeta(meta);
        return copy;
    }

    /**
     * B-240 visual key resolution: explicit {@code visual_id} wins; otherwise
     * {@code ai_combo_hash} resolves to {@code ai:<hash>} (already-prefixed hashes are kept).
     * Returns empty string when neither is present.
     */
    public static String resolveVisualKey(ItemStack stack) {
        String visualId = readVisualId(stack);
        if (!visualId.isEmpty()) {
            return visualId;
        }
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return "";
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return "";
        }
        String hash = readString(meta.getPersistentDataContainer(), CookingKeys.AI_COMBO_HASH);
        if (hash.isEmpty()) {
            return "";
        }
        return hash.startsWith("ai:") ? hash : "ai:" + hash;
    }

    /** Normalizes an AI combo hash to the canonical {@code ai:<hash>} visual-key form. */
    public static String normalizeAiVisualKey(String comboHash) {
        String safe = comboHash == null ? "" : comboHash.strip();
        if (safe.isEmpty()) {
            return "";
        }
        return safe.startsWith("ai:") ? safe : "ai:" + safe;
    }

    public static boolean isDish(ItemStack item) {
        return readDishMeta(item).isPresent();
    }

    public static boolean isFeastPlaceable(ItemStack item) {
        return readDishMeta(item).map(StoredDishMeta::feastTable).orElse(false);
    }

    public static String effectDisplayName(String effectType) {
        String norm = CookingBuffCaps.normalize(effectType);
        return EFFECT_JP_NAMES.getOrDefault(norm, norm);
    }

    public static String formatBuffLine(BuffSpec buff) {
        if (buff == null || !buff.hasPotionEffect()) {
            return "";
        }
        String name = effectDisplayName(buff.effectType());
        String roman = switch (buff.amplifier()) {
            case 0 -> "I";
            case 1 -> "II";
            case 2 -> "III";
            default -> String.valueOf(buff.amplifier() + 1);
        };
        int sec = Math.max(0, buff.durationSeconds());
        int min = sec / 60;
        int rem = sec % 60;
        return String.format(Locale.ROOT, "%s %s (%02d:%02d)", name, roman, min, rem);
    }

    private static int clampStars(int stars) {
        return Math.max(1, Math.min(3, stars));
    }

    private static String starGlyphs(int stars) {
        return "★".repeat(clampStars(stars));
    }

    private static String starBar(int stars) {
        int s = clampStars(stars);
        return "★".repeat(s) + "☆".repeat(3 - s);
    }

    private static Material baseMaterialForCategory(DishCategory category) {
        return switch (category) {
            case JAPANESE_SEAFOOD -> Material.COOKED_SALMON;
            case EXPLORATION_WORK -> Material.BREAD;
            case SWEETS_DRINKS -> Material.PUMPKIN_PIE;
            case HEARTY_MEAT, FEAST_PLATTER, BOSS_FEAST -> Material.COOKED_BEEF;
        };
    }

    public static Material baseMaterialForVessel(AiVesselType vessel, boolean bizarre) {
        if (bizarre || vessel == AiVesselType.BIZARRE) {
            return Material.COOKIE;
        }
        return switch (vessel) {
            case FUNAMORI -> Material.COOKED_SALMON;
            case DESSERT, DRINK -> Material.PUMPKIN_PIE;
            default -> Material.COOKED_BEEF;
        };
    }

    private static String encodeBuffs(List<BuffSpec> buffs) {
        if (buffs == null || buffs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (BuffSpec b : buffs) {
            if (b == null || !b.hasPotionEffect()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(CookingBuffCaps.normalize(b.effectType()))
                    .append(':').append(b.amplifier())
                    .append(':').append(b.durationSeconds())
                    .append(':').append(b.satiety() ? '1' : '0');
        }
        return sb.toString();
    }

    private static List<BuffSpec> decodeBuffs(String raw, boolean bizarre) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<BuffSpec> out = new ArrayList<>();
        for (String entry : raw.split(";")) {
            String[] parts = entry.split(":");
            if (parts.length < 3) {
                continue;
            }
            try {
                String eff = parts[0].strip();
                int amp = Integer.parseInt(parts[1].strip());
                int dur = Integer.parseInt(parts[2].strip());
                boolean sat = parts.length >= 4 && "1".equals(parts[3].strip());
                BuffSpec spec = new BuffSpec(eff, amp, dur, sat);
                Optional<BuffSpec> clamped = bizarre
                        ? CookingBuffCaps.clampBizarre(spec)
                        : CookingBuffCaps.clamp(spec);
                clamped.ifPresent(out::add);
            } catch (NumberFormatException ignored) {
            }
        }
        return List.copyOf(out);
    }

    private static String readString(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.STRING)) {
                String v = pdc.get(key, PersistentDataType.STRING);
                return v == null ? "" : v.strip();
            }
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    private static int readInt(PersistentDataContainer pdc, NamespacedKey key, int fallback) {
        try {
            if (pdc.has(key, PersistentDataType.INTEGER)) {
                Integer v = pdc.get(key, PersistentDataType.INTEGER);
                return v == null ? fallback : v;
            }
        } catch (RuntimeException ignored) {
        }
        return fallback;
    }

    private static byte readByte(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.BYTE)) {
                Byte v = pdc.get(key, PersistentDataType.BYTE);
                return v == null ? 0 : v;
            }
        } catch (RuntimeException ignored) {
        }
        return 0;
    }
}
