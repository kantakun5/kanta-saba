package dev.fugu.potions.alchemy;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.potions.BossPotionSpecs;
import dev.fugu.potions.PotionKind;
import dev.fugu.potions.PotionTexts;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.potion.PotionType;

/**
 * Pure-Java recipe catalog & cauldron matcher for all Fugu potions and MC 26.2 vanilla potions.
 * 王殺し霊薬 4 種は精錬残滓を疑似キー {@code refined:<refined_id>} で表す（素材は PDC 識別）。
 */
public final class AlchemyRecipeCatalog {
    public static final int MAX_CAULDRON_INGREDIENTS = 6;
    public static final String MODIFIER_HINT_JA = "赤石:延長 / 光石:II / 火薬:投擲 / 竜息:残留";

    public enum VanillaForm {
        NORMAL,
        SPLASH,
        LINGERING
    }

    public enum BrewModifier {
        NONE,
        EXTENDED,
        UPGRADED,
        SPLASH,
        LINGERING;

        public static BrewModifier parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return NONE;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                return NONE;
            }
        }
    }

    public record BaseSpec(PotionType potionType, VanillaForm form, boolean isFugu) {
        public static final BaseSpec WATER = new BaseSpec(PotionType.WATER, VanillaForm.NORMAL, false);
        public static final BaseSpec AWKWARD = new BaseSpec(PotionType.AWKWARD, VanillaForm.NORMAL, false);

        public BaseSpec {
            potionType = potionType == null ? PotionType.WATER : potionType;
            form = form == null ? VanillaForm.NORMAL : form;
        }
    }

    public record FuguRecipe(PotionKind kind, List<String> ingredients, boolean awkwardBrewable) {}

    public record VanillaRecipe(
            String id,
            String nameJa,
            String summaryJa,
            int liquidRgb,
            List<String> ingredients,
            PotionType baseType,
            PotionType extendedType,
            PotionType upgradedType) {

        public String modifiersJa() {
            ArrayList<String> parts = new ArrayList<>();
            if (extendedType != null) {
                parts.add("赤石:延長");
            }
            if (upgradedType != null) {
                parts.add("光石:II");
            }
            parts.add("火薬:投擲");
            parts.add("竜息:残留");
            return String.join(" / ", parts);
        }
    }

    public enum MatchOutcome {
        FUGU,
        VANILLA,
        BLOCKED_FUGU_MODIFIER,
        INCOMPLETE,
        EMPTY
    }

    public record PotMatch(
            MatchOutcome outcome,
            PotionKind fuguKind,
            boolean mysteryFallback,
            PotionType vanillaType,
            VanillaForm vanillaForm,
            String previewNameJa,
            int previewRgb) {

        public static PotMatch empty() {
            return new PotMatch(MatchOutcome.EMPTY, null, false, null, null, "", 0x3D6BA8);
        }

        public static PotMatch incomplete(String hintJa, int rgb) {
            return new PotMatch(MatchOutcome.INCOMPLETE, null, false, null, null, hintJa, rgb);
        }

        public static PotMatch blockedModifier() {
            return new PotMatch(
                    MatchOutcome.BLOCKED_FUGU_MODIFIER,
                    null,
                    false,
                    null,
                    null,
                    "Fuguポーションにバニラ強化は混ぜられません",
                    0xB83232);
        }

        public static PotMatch fugu(PotionKind kind, boolean mysteryFallback) {
            return new PotMatch(
                    MatchOutcome.FUGU,
                    kind,
                    mysteryFallback,
                    null,
                    null,
                    PotionTexts.name(kind),
                    PotionTexts.liquidRgb(kind));
        }

        public static PotMatch vanilla(PotionType type, VanillaForm form) {
            return new PotMatch(
                    MatchOutcome.VANILLA,
                    null,
                    false,
                    type,
                    form,
                    vanillaPotionNameJa(type, form),
                    vanillaColorRgb(type));
        }
    }

    private static final Set<String> VANILLA_MODIFIERS =
            Set.of("redstone", "glowstone_dust", "gunpowder", "dragon_breath", "fermented_spider_eye");

    private static final Set<String> DISALLOWED_EXACT_MATERIALS = Set.of(
            "bucket",
            "bundle",
            "shulker_box",
            "bow",
            "crossbow",
            "trident",
            "shield",
            "elytra",
            "mace",
            "totem_of_undying",
            "flint_and_steel",
            "shears",
            "fishing_rod",
            "brush",
            "compass",
            "recovery_compass",
            "clock",
            "writable_book",
            "written_book",
            "filled_map",
            "name_tag",
            "saddle",
            "lead",
            "cauldron",
            "stick",
            "blaze_rod",
            "glass_bottle",
            "potion",
            "splash_potion",
            "lingering_potion",
            "tipped_arrow",
            "enchanted_book",
            "ominous_bottle",
            "wolf_armor");

    public record PlainItemCheck(
            String normalizedMaterial,
            boolean hasEnchants,
            boolean hasCustomName,
            boolean hasItemName,
            boolean hasLocalizedName,
            boolean hasLore,
            boolean hasCustomPdc,
            boolean hasCustomModelData,
            boolean hasAttributeModifiers,
            boolean unbreakable,
            boolean hasItemModel,
            boolean hasGlintOverride,
            boolean damaged,
            boolean blockStateMeta,
            boolean specialMeta) {

        public boolean isPlainIngredient() {
            if (normalizedMaterial == null || isDisallowedMaterialKey(normalizedMaterial)) {
                return false;
            }
            return !hasEnchants
                    && !hasCustomName
                    && !hasItemName
                    && !hasLocalizedName
                    && !hasLore
                    && !hasCustomPdc
                    && !hasCustomModelData
                    && !hasAttributeModifiers
                    && !unbreakable
                    && !hasItemModel
                    && !hasGlintOverride
                    && !damaged
                    && !blockStateMeta
                    && !specialMeta;
        }
    }

    public static boolean isDisallowedMaterialKey(String normalizedKey) {
        if (normalizedKey == null || normalizedKey.isEmpty()) {
            return true;
        }
        if (DISALLOWED_EXACT_MATERIALS.contains(normalizedKey)) {
            return true;
        }
        if (normalizedKey.endsWith("_bucket")
                || normalizedKey.endsWith("_shulker_box")
                || normalizedKey.endsWith("_bundle")
                || normalizedKey.endsWith("_sword")
                || normalizedKey.endsWith("_pickaxe")
                || normalizedKey.endsWith("_axe")
                || normalizedKey.endsWith("_shovel")
                || normalizedKey.endsWith("_hoe")
                || normalizedKey.endsWith("_chestplate")
                || normalizedKey.endsWith("_leggings")
                || normalizedKey.endsWith("_boots")
                || normalizedKey.endsWith("_horse_armor")) {
            return true;
        }
        return normalizedKey.endsWith("_helmet") && !"turtle_helmet".equals(normalizedKey);
    }

    /** B-251 王殺し霊薬の解禁ゲート。プラグイン起動時に config から設定され、既定 OFF。 */
    private static volatile boolean bossPotionsEnabled;

    public static void setBossPotionsEnabled(boolean enabled) {
        bossPotionsEnabled = enabled;
    }

    public static boolean isBossPotionsEnabled() {
        return bossPotionsEnabled;
    }

    private static final Map<String, String> MATERIAL_NAMES_JA = buildMaterialNamesJa();
    private static final List<FuguRecipe> FUGU_RECIPES = buildFuguRecipes();
    private static final Map<PotionKind, FuguRecipe> FUGU_BY_KIND = indexFuguByKind();
    private static final List<VanillaRecipe> VANILLA_RECIPES = buildVanillaRecipes();
    private static final Map<String, VanillaRecipe> VANILLA_BY_ID = indexVanillaById();
    private static final Set<String> KNOWN_VANILLA_INGREDIENTS = buildKnownVanillaIngredients();

    private AlchemyRecipeCatalog() {}

    public static List<FuguRecipe> fuguRecipes() {
        return FUGU_RECIPES;
    }

    public static FuguRecipe fuguRecipe(PotionKind kind) {
        return kind == null ? null : FUGU_BY_KIND.get(kind);
    }

    public static List<VanillaRecipe> vanillaRecipes() {
        return VANILLA_RECIPES;
    }

    public static VanillaRecipe vanillaRecipe(String id) {
        if (id == null) {
            return null;
        }
        return VANILLA_BY_ID.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public static String normalizeMaterial(String raw) {
        if (raw == null) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        if (key.startsWith(BossPotionSpecs.REFINED_KEY_PREFIX)) {
            return BossPotionSpecs.parseRefinedIngredientKey(key)
                    .map(BossPotionSpecs::refinedIngredientKey)
                    .orElse(null);
        }
        if (key.startsWith("minecraft:")) {
            key = key.substring("minecraft:".length());
        }
        if (key.isEmpty() || !key.matches("[a-z0-9_]+")) {
            return null;
        }
        return key;
    }

    public static String materialNameJa(String materialKey) {
        String key = normalizeMaterial(materialKey);
        if (key == null) {
            return "不明な素材";
        }
        if (BossPotionSpecs.isRefinedIngredientKey(key)) {
            return BossPotionSpecs.parseRefinedIngredientKey(key)
                    .flatMap(BossResidueCatalog::byRefinedId)
                    .map(BossResidueCatalog.Residue::refinedName)
                    .orElse("精錬残滓");
        }
        String mapped = MATERIAL_NAMES_JA.get(key);
        if (mapped != null) {
            return mapped;
        }
        return key;
    }

    public static List<String> materialNamesJa(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        ArrayList<String> names = new ArrayList<>(keys.size());
        for (String key : keys) {
            names.add(materialNameJa(key));
        }
        return List.copyOf(names);
    }

    public static boolean isVanillaModifier(String materialKey) {
        String key = normalizeMaterial(materialKey);
        return key != null && VANILLA_MODIFIERS.contains(key);
    }

    public static boolean isKnownBrewInput(String materialKey) {
        String key = normalizeMaterial(materialKey);
        if (key == null) {
            return false;
        }
        if (BossPotionSpecs.isRefinedIngredientKey(key)) {
            return true;
        }
        if (KNOWN_VANILLA_INGREDIENTS.contains(key)) {
            return true;
        }
        for (FuguRecipe recipe : FUGU_RECIPES) {
            if (recipe.ingredients().contains(key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evaluates the contents of an alchemy cauldron.
     */
    public static PotMatch matchPot(BaseSpec base, List<String> rawIngredients) {
        BaseSpec effectiveBase = base == null ? BaseSpec.WATER : base;
        if (effectiveBase.isFugu()) {
            return PotMatch.blockedModifier();
        }
        List<String> ingredients = normalizeList(rawIngredients);
        if (ingredients.isEmpty()) {
            if (effectiveBase.potionType() == PotionType.WATER
                    && effectiveBase.form() == VanillaForm.NORMAL) {
                return PotMatch.empty();
            }
            return PotMatch.incomplete("強化素材を投げ込もう", vanillaColorRgb(effectiveBase.potionType()));
        }

        // 1. Check exact non-mystery Fugu recipes (existing 13 + new 9)
        FuguRecipe directFugu = matchExactNonMysteryFugu(effectiveBase, ingredients);
        if (directFugu != null) {
            return PotMatch.fugu(directFugu.kind(), false);
        }

        // 2. Reject adding vanilla modifier onto a completed non-mystery Fugu recipe
        if (isFuguWithTrailingModifier(effectiveBase, ingredients)) {
            return PotMatch.blockedModifier();
        }

        // 3. Try MC 26.2 full vanilla brewing chain (before MYSTERY_BREW so dragon_breath + gunpowder works in any order)
        VanillaState vanilla = resolveVanillaChain(effectiveBase.potionType(), effectiveBase.form(), ingredients);
        if (vanilla != null) {
            return PotMatch.vanilla(vanilla.type(), vanilla.form());
        }

        // 4. Explicit dragon_breath mystery_brew (only when it did not form a vanilla lingering brew)
        if (isExplicitMysteryBrew(effectiveBase, ingredients)) {
            return PotMatch.fugu(PotionKind.MYSTERY_BREW, false);
        }

        // 5. Mystery Brew fallback when 3+ unmatched ingredients are combined
        if (ingredients.size() >= 3) {
            return PotMatch.fugu(PotionKind.MYSTERY_BREW, true);
        }

        return PotMatch.incomplete("素材を追加（3種以上で闇鍋も調合可）", 0x5B4A7A);
    }

    public static PotionType applyVanillaModifier(PotionType base, BrewModifier modifier) {
        if (base == null || modifier == null || modifier == BrewModifier.NONE) {
            return base;
        }
        return switch (modifier) {
            case EXTENDED -> extendType(base);
            case UPGRADED -> upgradeType(base);
            case NONE, SPLASH, LINGERING -> base;
        };
    }

    public static VanillaForm formForModifier(BrewModifier modifier) {
        if (modifier == null) {
            return VanillaForm.NORMAL;
        }
        return switch (modifier) {
            case SPLASH -> VanillaForm.SPLASH;
            case LINGERING -> VanillaForm.LINGERING;
            case NONE, EXTENDED, UPGRADED -> VanillaForm.NORMAL;
        };
    }

    public static String vanillaPotionNameJa(PotionType type, VanillaForm form) {
        String prefix = switch (form == null ? VanillaForm.NORMAL : form) {
            case NORMAL -> "";
            case SPLASH -> "スプラッシュ";
            case LINGERING -> "残留";
        };
        String core = switch (type) {
            case WATER -> "水入り瓶";
            case AWKWARD -> "奇妙なポーション";
            case MUNDANE -> "ありふれたポーション";
            case THICK -> "濃厚なポーション";
            case NIGHT_VISION -> "暗視のポーション";
            case LONG_NIGHT_VISION -> "暗視のポーション（延長）";
            case INVISIBILITY -> "透明化のポーション";
            case LONG_INVISIBILITY -> "透明化のポーション（延長）";
            case LEAPING -> "跳躍のポーション";
            case LONG_LEAPING -> "跳躍のポーション（延長）";
            case STRONG_LEAPING -> "跳躍のポーション II";
            case FIRE_RESISTANCE -> "耐火のポーション";
            case LONG_FIRE_RESISTANCE -> "耐火のポーション（延長）";
            case SWIFTNESS -> "俊敏のポーション";
            case LONG_SWIFTNESS -> "俊敏のポーション（延長）";
            case STRONG_SWIFTNESS -> "俊敏のポーション II";
            case SLOWNESS -> "鈍化のポーション";
            case LONG_SLOWNESS -> "鈍化のポーション（延長）";
            case STRONG_SLOWNESS -> "鈍化のポーション II";
            case WATER_BREATHING -> "水中呼吸のポーション";
            case LONG_WATER_BREATHING -> "水中呼吸のポーション（延長）";
            case HEALING -> "治癒のポーション";
            case STRONG_HEALING -> "治癒のポーション II";
            case HARMING -> "負傷のポーション";
            case STRONG_HARMING -> "負傷のポーション II";
            case POISON -> "毒のポーション";
            case LONG_POISON -> "毒のポーション（延長）";
            case STRONG_POISON -> "毒のポーション II";
            case REGENERATION -> "再生のポーション";
            case LONG_REGENERATION -> "再生のポーション（延長）";
            case STRONG_REGENERATION -> "再生のポーション II";
            case STRENGTH -> "力のポーション";
            case LONG_STRENGTH -> "力のポーション（延長）";
            case STRONG_STRENGTH -> "力のポーション II";
            case WEAKNESS -> "弱体化のポーション";
            case LONG_WEAKNESS -> "弱体化のポーション（延長）";
            case LUCK -> "幸運のポーション";
            case TURTLE_MASTER -> "タートルマスターのポーション";
            case LONG_TURTLE_MASTER -> "タートルマスターのポーション（延長）";
            case STRONG_TURTLE_MASTER -> "タートルマスターのポーション II";
            case SLOW_FALLING -> "低速落下のポーション";
            case LONG_SLOW_FALLING -> "低速落下のポーション（延長）";
            case WIND_CHARGED -> "ウィンドチャージのポーション";
            case WEAVING -> "巣張りのポーション";
            case OOZING -> "スライム化のポーション";
            case INFESTED -> "虫食いのポーション";
        };
        return prefix.isEmpty() ? core : prefix + " " + core;
    }

    public static int vanillaColorRgb(PotionType type) {
        if (type == null) {
            return 0x385DC6;
        }
        return switch (type) {
            case WATER, AWKWARD, MUNDANE, THICK -> 0x385DC6;
            case NIGHT_VISION, LONG_NIGHT_VISION -> 0xC2FF66;
            case INVISIBILITY, LONG_INVISIBILITY -> 0xF6F6F6;
            case LEAPING, LONG_LEAPING, STRONG_LEAPING -> 0xFDFF84;
            case FIRE_RESISTANCE, LONG_FIRE_RESISTANCE -> 0xFF9900;
            case SWIFTNESS, LONG_SWIFTNESS, STRONG_SWIFTNESS -> 0x33EBFF;
            case SLOWNESS, LONG_SLOWNESS, STRONG_SLOWNESS -> 0x8BAFE0;
            case WATER_BREATHING, LONG_WATER_BREATHING -> 0x98DAC0;
            case HEALING, STRONG_HEALING -> 0xF82423;
            case HARMING, STRONG_HARMING -> 0xA9656A;
            case POISON, LONG_POISON, STRONG_POISON -> 0x87A363;
            case REGENERATION, LONG_REGENERATION, STRONG_REGENERATION -> 0xCD5CAB;
            case STRENGTH, LONG_STRENGTH, STRONG_STRENGTH -> 0xFFC700;
            case WEAKNESS, LONG_WEAKNESS -> 0x484D48;
            case LUCK -> 0x59C106;
            case TURTLE_MASTER, LONG_TURTLE_MASTER, STRONG_TURTLE_MASTER -> 0xA05CF0;
            case SLOW_FALLING, LONG_SLOW_FALLING -> 0xF3CFB9;
            case WIND_CHARGED -> 0xBDC9FF;
            case WEAVING -> 0x78695A;
            case OOZING -> 0x99FFA3;
            case INFESTED -> 0x8C9B8C;
        };
    }

    private static FuguRecipe matchExactNonMysteryFugu(BaseSpec base, List<String> ingredients) {
        boolean waterBase = base.potionType() == PotionType.WATER && base.form() == VanillaForm.NORMAL;
        boolean awkwardBase = base.potionType() == PotionType.AWKWARD && base.form() == VanillaForm.NORMAL;
        if (!waterBase && !awkwardBase) {
            return null;
        }
        for (FuguRecipe recipe : FUGU_RECIPES) {
            if (recipe.kind() == PotionKind.MYSTERY_BREW) {
                continue;
            }
            if (recipe.kind().isBossPrep() && !bossPotionsEnabled) {
                continue;
            }
            if (waterBase && sameMultiset(recipe.ingredients(), ingredients)) {
                return recipe;
            }
            if (awkwardBase && recipe.awkwardBrewable()) {
                List<String> withoutWart = stripOne(recipe.ingredients(), "nether_wart");
                if (sameMultiset(withoutWart, ingredients)) {
                    return recipe;
                }
            }
        }
        return null;
    }

    private static boolean isExplicitMysteryBrew(BaseSpec base, List<String> ingredients) {
        boolean waterBase = base.potionType() == PotionType.WATER && base.form() == VanillaForm.NORMAL;
        boolean awkwardBase = base.potionType() == PotionType.AWKWARD && base.form() == VanillaForm.NORMAL;
        if (!waterBase && !awkwardBase) {
            return false;
        }
        if (sameMultiset(List.of("dragon_breath"), ingredients)) {
            return true;
        }
        return waterBase && sameMultiset(List.of("nether_wart", "dragon_breath"), ingredients);
    }

    private static boolean isFuguWithTrailingModifier(BaseSpec base, List<String> ingredients) {
        if (ingredients.size() < 2) {
            return false;
        }
        for (int i = 0; i < ingredients.size(); i++) {
            String candidateMod = ingredients.get(i);
            if (!isVanillaModifier(candidateMod)) {
                continue;
            }
            ArrayList<String> withoutMod = new ArrayList<>(ingredients.size() - 1);
            for (int j = 0; j < ingredients.size(); j++) {
                if (j != i) {
                    withoutMod.add(ingredients.get(j));
                }
            }
            FuguRecipe match = matchExactNonMysteryFugu(base, withoutMod);
            if (match != null) {
                return true;
            }
        }
        return false;
    }

    private record VanillaState(PotionType type, VanillaForm form) {}

    private static VanillaState resolveVanillaChain(
            PotionType startType, VanillaForm startForm, List<String> ingredients) {
        int n = ingredients.size();
        if (n == 0 || n > MAX_CAULDRON_INGREDIENTS) {
            return null;
        }
        // Small N (<= 6): bitmask BFS over subsets to allow order-independent brewing steps
        int fullMask = (1 << n) - 1;
        record SearchNode(VanillaState state, int mask) {}
        ArrayDeque<SearchNode> queue = new ArrayDeque<>();
        Set<SearchNode> visited = new HashSet<>();
        SearchNode root = new SearchNode(new VanillaState(startType, startForm), 0);
        queue.add(root);
        visited.add(root);
        while (!queue.isEmpty()) {
            SearchNode cur = queue.poll();
            if (cur.mask() == fullMask) {
                return cur.state();
            }
            for (int i = 0; i < n; i++) {
                if ((cur.mask() & (1 << i)) != 0) {
                    continue;
                }
                VanillaState next = stepVanilla(cur.state(), ingredients.get(i));
                if (next == null) {
                    continue;
                }
                SearchNode nextNode = new SearchNode(next, cur.mask() | (1 << i));
                if (visited.add(nextNode)) {
                    queue.add(nextNode);
                }
            }
        }
        return null;
    }

    private static VanillaState stepVanilla(VanillaState cur, String ingredient) {
        PotionType type = cur.type();
        VanillaForm form = cur.form();

        if ("gunpowder".equals(ingredient)) {
            return form == VanillaForm.NORMAL ? new VanillaState(type, VanillaForm.SPLASH) : null;
        }
        if ("dragon_breath".equals(ingredient)) {
            return form == VanillaForm.SPLASH ? new VanillaState(type, VanillaForm.LINGERING) : null;
        }
        if ("nether_wart".equals(ingredient)) {
            return type == PotionType.WATER ? new VanillaState(PotionType.AWKWARD, form) : null;
        }
        if ("redstone".equals(ingredient)) {
            PotionType next = extendType(type);
            return next != null ? new VanillaState(next, form) : null;
        }
        if ("glowstone_dust".equals(ingredient)) {
            PotionType next = upgradeType(type);
            return next != null ? new VanillaState(next, form) : null;
        }
        if ("fermented_spider_eye".equals(ingredient)) {
            PotionType next = corruptType(type);
            return next != null ? new VanillaState(next, form) : null;
        }
        if (type == PotionType.AWKWARD) {
            PotionType brewed = awkwardMainIngredient(ingredient);
            return brewed != null ? new VanillaState(brewed, form) : null;
        }
        return null;
    }

    private static PotionType awkwardMainIngredient(String ingredient) {
        return switch (ingredient) {
            case "sugar" -> PotionType.SWIFTNESS;
            case "rabbit_foot" -> PotionType.LEAPING;
            case "blaze_powder" -> PotionType.STRENGTH;
            case "glistering_melon_slice" -> PotionType.HEALING;
            case "ghast_tear" -> PotionType.REGENERATION;
            case "magma_cream" -> PotionType.FIRE_RESISTANCE;
            case "pufferfish" -> PotionType.WATER_BREATHING;
            case "golden_carrot" -> PotionType.NIGHT_VISION;
            case "spider_eye" -> PotionType.POISON;
            case "phantom_membrane" -> PotionType.SLOW_FALLING;
            case "turtle_helmet" -> PotionType.TURTLE_MASTER;
            case "slime_block" -> PotionType.OOZING;
            case "cobweb" -> PotionType.WEAVING;
            case "breeze_rod" -> PotionType.WIND_CHARGED;
            case "stone" -> PotionType.INFESTED;
            default -> null;
        };
    }

    private static PotionType corruptType(PotionType type) {
        return switch (type) {
            case WATER, MUNDANE, THICK -> PotionType.WEAKNESS;
            case NIGHT_VISION -> PotionType.INVISIBILITY;
            case LONG_NIGHT_VISION -> PotionType.LONG_INVISIBILITY;
            case SWIFTNESS, LEAPING -> PotionType.SLOWNESS;
            case LONG_SWIFTNESS, LONG_LEAPING -> PotionType.LONG_SLOWNESS;
            case STRONG_SWIFTNESS, STRONG_LEAPING -> PotionType.STRONG_SLOWNESS;
            case HEALING, POISON, LONG_POISON -> PotionType.HARMING;
            case STRONG_HEALING, STRONG_POISON -> PotionType.STRONG_HARMING;
            default -> null;
        };
    }

    private static PotionType extendType(PotionType type) {
        return switch (type) {
            case NIGHT_VISION -> PotionType.LONG_NIGHT_VISION;
            case INVISIBILITY -> PotionType.LONG_INVISIBILITY;
            case LEAPING, STRONG_LEAPING -> PotionType.LONG_LEAPING;
            case FIRE_RESISTANCE -> PotionType.LONG_FIRE_RESISTANCE;
            case SWIFTNESS, STRONG_SWIFTNESS -> PotionType.LONG_SWIFTNESS;
            case SLOWNESS, STRONG_SLOWNESS -> PotionType.LONG_SLOWNESS;
            case WATER_BREATHING -> PotionType.LONG_WATER_BREATHING;
            case POISON, STRONG_POISON -> PotionType.LONG_POISON;
            case REGENERATION, STRONG_REGENERATION -> PotionType.LONG_REGENERATION;
            case STRENGTH, STRONG_STRENGTH -> PotionType.LONG_STRENGTH;
            case WEAKNESS -> PotionType.LONG_WEAKNESS;
            case TURTLE_MASTER, STRONG_TURTLE_MASTER -> PotionType.LONG_TURTLE_MASTER;
            case SLOW_FALLING -> PotionType.LONG_SLOW_FALLING;
            default -> null;
        };
    }

    private static PotionType upgradeType(PotionType type) {
        return switch (type) {
            case LEAPING, LONG_LEAPING -> PotionType.STRONG_LEAPING;
            case SWIFTNESS, LONG_SWIFTNESS -> PotionType.STRONG_SWIFTNESS;
            case SLOWNESS, LONG_SLOWNESS -> PotionType.STRONG_SLOWNESS;
            case HEALING -> PotionType.STRONG_HEALING;
            case HARMING -> PotionType.STRONG_HARMING;
            case POISON, LONG_POISON -> PotionType.STRONG_POISON;
            case REGENERATION, LONG_REGENERATION -> PotionType.STRONG_REGENERATION;
            case STRENGTH, LONG_STRENGTH -> PotionType.STRONG_STRENGTH;
            case TURTLE_MASTER, LONG_TURTLE_MASTER -> PotionType.STRONG_TURTLE_MASTER;
            default -> null;
        };
    }

    private static List<String> normalizeList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        ArrayList<String> out = new ArrayList<>(raw.size());
        for (String item : raw) {
            String key = normalizeMaterial(item);
            if (key != null) {
                out.add(key);
            }
        }
        return out;
    }

    private static boolean sameMultiset(List<String> expected, List<String> actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        ArrayList<String> a = new ArrayList<>(expected);
        ArrayList<String> b = new ArrayList<>(actual);
        Collections.sort(a);
        Collections.sort(b);
        return a.equals(b);
    }

    private static List<String> stripOne(List<String> list, String target) {
        ArrayList<String> out = new ArrayList<>(list.size());
        boolean removed = false;
        for (String s : list) {
            if (!removed && s.equals(target)) {
                removed = true;
            } else {
                out.add(s);
            }
        }
        return out;
    }

    private static List<FuguRecipe> buildFuguRecipes() {
        return List.of(
                new FuguRecipe(PotionKind.AMPLIFY, List.of("nether_wart", "amethyst_shard"), true),
                new FuguRecipe(PotionKind.LOW_GRAVITY, List.of("nether_wart", "feather"), true),
                new FuguRecipe(PotionKind.HIGH_GRAVITY, List.of("nether_wart", "iron_ingot"), true),
                new FuguRecipe(PotionKind.SHRINK, List.of("nether_wart", "brown_mushroom"), true),
                new FuguRecipe(PotionKind.GROW, List.of("nether_wart", "red_mushroom"), true),
                new FuguRecipe(PotionKind.DEALT_UP, List.of("nether_wart", "flint"), true),
                new FuguRecipe(PotionKind.TAKEN_UP, List.of("nether_wart", "bone"), true),
                new FuguRecipe(PotionKind.FOOD_DOUBLE, List.of("nether_wart", "bread"), true),
                new FuguRecipe(PotionKind.FOOD_HALF, List.of("nether_wart", "rotten_flesh"), true),
                new FuguRecipe(PotionKind.POOP_SMELL, List.of("nether_wart", "cocoa_beans"), true),
                new FuguRecipe(PotionKind.POOP_SLIP, List.of("nether_wart", "slime_ball"), true),
                new FuguRecipe(PotionKind.FOV_WIDE, List.of("nether_wart", "glass_pane"), true),
                new FuguRecipe(PotionKind.FOV_NARROW, List.of("nether_wart", "spyglass"), true),
                new FuguRecipe(PotionKind.MAGNET, List.of("redstone_block", "iron_ingot"), false),
                new FuguRecipe(PotionKind.ORE_SONAR, List.of("echo_shard", "glowstone_dust"), false),
                new FuguRecipe(PotionKind.MOON_LEAP, List.of("rabbit_foot", "slime_ball"), false),
                new FuguRecipe(PotionKind.DASH_WIND, List.of("breeze_rod", "sugar"), false),
                new FuguRecipe(PotionKind.DECOY_CLONE, List.of("ender_pearl", "phantom_membrane"), false),
                new FuguRecipe(PotionKind.RAINBOW_AURA, List.of("prismarine_crystals", "amethyst_shard"), false),
                new FuguRecipe(PotionKind.TITAN_REACH, List.of("copper_block", "spyglass"), false),
                new FuguRecipe(PotionKind.FEATHER_STEP, List.of("blue_ice", "feather"), false),
                new FuguRecipe(PotionKind.DOUBLE_XP, List.of("lapis_block", "experience_bottle"), false),
                new FuguRecipe(PotionKind.MYSTERY_BREW, List.of("dragon_breath"), true),
                // B-251 王殺し霊薬: ベース素材 nether_wart + 精錬残滓（代替 2 種を別エントリで表現）。
                new FuguRecipe(PotionKind.BOSS_SLAYER_GUARD,
                        List.of("nether_wart", "refined:chogath_refined"), true),
                new FuguRecipe(PotionKind.BOSS_SLAYER_GUARD,
                        List.of("nether_wart", "refined:iron_warden_refined"), true),
                new FuguRecipe(PotionKind.BOSS_SLAYER_FOCUS,
                        List.of("nether_wart", "refined:ignis_rex_refined"), true),
                new FuguRecipe(PotionKind.BOSS_SLAYER_FOCUS,
                        List.of("nether_wart", "refined:arch_lich_refined"), true),
                new FuguRecipe(PotionKind.BOSS_SLAYER_PURGE,
                        List.of("nether_wart", "refined:glacies_mech_refined"), true),
                new FuguRecipe(PotionKind.BOSS_SLAYER_PURGE,
                        List.of("nether_wart", "refined:forge_titan_refined"), true),
                new FuguRecipe(PotionKind.ABYSS_ELIXIR,
                        List.of("refined:void_sovereign_refined", "refined:ashvald_refined"), false));
    }

    private static Map<PotionKind, FuguRecipe> indexFuguByKind() {
        LinkedHashMap<PotionKind, FuguRecipe> map = new LinkedHashMap<>();
        for (FuguRecipe recipe : FUGU_RECIPES) {
            map.put(recipe.kind(), recipe);
        }
        return Collections.unmodifiableMap(map);
    }

    private static List<VanillaRecipe> buildVanillaRecipes() {
        return List.of(
                vanillaEntry("swiftness", "俊敏のポーション", "移動速度上昇", 3402751, List.of("nether_wart", "sugar"), PotionType.SWIFTNESS, PotionType.LONG_SWIFTNESS, PotionType.STRONG_SWIFTNESS),
                vanillaEntry("leaping", "跳躍のポーション", "跳躍力上昇", 0xFDFF84, List.of("nether_wart", "rabbit_foot"), PotionType.LEAPING, PotionType.LONG_LEAPING, PotionType.STRONG_LEAPING),
                vanillaEntry("strength", "力のポーション", "近接攻撃力上昇", 0xFFC700, List.of("nether_wart", "blaze_powder"), PotionType.STRENGTH, PotionType.LONG_STRENGTH, PotionType.STRONG_STRENGTH),
                vanillaEntry("healing", "治癒のポーション", "即時HP回復", 0xF82423, List.of("nether_wart", "glistering_melon_slice"), PotionType.HEALING, null, PotionType.STRONG_HEALING),
                vanillaEntry("regeneration", "再生のポーション", "継続HP回復", 0xCD5CAB, List.of("nether_wart", "ghast_tear"), PotionType.REGENERATION, PotionType.LONG_REGENERATION, PotionType.STRONG_REGENERATION),
                vanillaEntry("fire_resistance", "耐火のポーション", "火炎・溶岩耐性", 0xFF9900, List.of("nether_wart", "magma_cream"), PotionType.FIRE_RESISTANCE, PotionType.LONG_FIRE_RESISTANCE, null),
                vanillaEntry("water_breathing", "水中呼吸のポーション", "酸素ゲージ減少無効", 0x98DAC0, List.of("nether_wart", "pufferfish"), PotionType.WATER_BREATHING, PotionType.LONG_WATER_BREATHING, null),
                vanillaEntry("night_vision", "暗視のポーション", "暗所・水中を明るく視認", 0xC2FF66, List.of("nether_wart", "golden_carrot"), PotionType.NIGHT_VISION, PotionType.LONG_NIGHT_VISION, null),
                vanillaEntry("invisibility", "透明化のポーション", "姿を消す（暗視＋発酵クモ目）", 0xF6F6F6, List.of("nether_wart", "golden_carrot", "fermented_spider_eye"), PotionType.INVISIBILITY, PotionType.LONG_INVISIBILITY, null),
                vanillaEntry("poison", "毒のポーション", "継続毒ダメージ", 0x87A363, List.of("nether_wart", "spider_eye"), PotionType.POISON, PotionType.LONG_POISON, PotionType.STRONG_POISON),
                vanillaEntry("slow_falling", "低速落下のポーション", "ゆっくり落下＆落下ダメ無効", 0xF3CFB9, List.of("nether_wart", "phantom_membrane"), PotionType.SLOW_FALLING, PotionType.LONG_SLOW_FALLING, null),
                vanillaEntry("turtle_master", "タートルマスターのポーション", "耐性III/IV＋移動低下", 0xA05CF0, List.of("nether_wart", "turtle_helmet"), PotionType.TURTLE_MASTER, PotionType.LONG_TURTLE_MASTER, PotionType.STRONG_TURTLE_MASTER),
                vanillaEntry("weakness", "弱体化のポーション", "近接攻撃力低下", 0x484D48, List.of("fermented_spider_eye"), PotionType.WEAKNESS, PotionType.LONG_WEAKNESS, null),
                vanillaEntry("slowness", "鈍化のポーション", "移動速度低下（俊敏/跳躍＋発酵クモ目）", 0x8BAFE0, List.of("nether_wart", "sugar", "fermented_spider_eye"), PotionType.SLOWNESS, PotionType.LONG_SLOWNESS, PotionType.STRONG_SLOWNESS),
                vanillaEntry("harming", "負傷のポーション", "即時ダメージ（治癒/毒＋発酵クモ目）", 0xA9656A, List.of("nether_wart", "glistering_melon_slice", "fermented_spider_eye"), PotionType.HARMING, null, PotionType.STRONG_HARMING),
                vanillaEntry("oozing", "スライム化のポーション", "撃破時にスライムが出現", 0x99FFA3, List.of("nether_wart", "slime_block"), PotionType.OOZING, null, null),
                vanillaEntry("weaving", "巣張りのポーション", "撃破時にクモの巣を展開", 0x78695A, List.of("nether_wart", "cobweb"), PotionType.WEAVING, null, null),
                vanillaEntry("wind_charged", "ウィンドチャージのポーション", "撃破時に風の爆発を発生", 0xBDC9FF, List.of("nether_wart", "breeze_rod"), PotionType.WIND_CHARGED, null, null),
                vanillaEntry("infested", "虫食いのポーション", "被ダメ時に確率でシルバーフィッシュ出現", 0x8C9B8C, List.of("nether_wart", "stone"), PotionType.INFESTED, null, null));
    }

    private static VanillaRecipe vanillaEntry(
            String id,
            String nameJa,
            String summaryJa,
            int rgb,
            List<String> ingredients,
            PotionType base,
            PotionType extended,
            PotionType upgraded) {
        return new VanillaRecipe(id, nameJa, summaryJa, rgb, ingredients, base, extended, upgraded);
    }

    private static Map<String, VanillaRecipe> indexVanillaById() {
        LinkedHashMap<String, VanillaRecipe> map = new LinkedHashMap<>();
        for (VanillaRecipe recipe : VANILLA_RECIPES) {
            map.put(recipe.id(), recipe);
        }
        return Collections.unmodifiableMap(map);
    }

    private static Set<String> buildKnownVanillaIngredients() {
        HashSet<String> set = new HashSet<>(VANILLA_MODIFIERS);
        set.add("nether_wart");
        for (VanillaRecipe recipe : VANILLA_RECIPES) {
            set.addAll(recipe.ingredients());
        }
        return Collections.unmodifiableSet(set);
    }

    private static Map<String, String> buildMaterialNamesJa() {
        HashMap<String, String> m = new HashMap<>();
        m.put("nether_wart", "ネザーウォート");
        m.put("amethyst_shard", "アメジストのかけら");
        m.put("feather", "羽根");
        m.put("iron_ingot", "鉄インゴット");
        m.put("brown_mushroom", "茶色のキノコ");
        m.put("red_mushroom", "赤色のキノコ");
        m.put("flint", "火打石");
        m.put("bone", "骨");
        m.put("bread", "パン");
        m.put("rotten_flesh", "腐った肉");
        m.put("cocoa_beans", "カカオ豆");
        m.put("slime_ball", "スライムボール");
        m.put("glass_pane", "ガラス板");
        m.put("spyglass", "望遠鏡");
        m.put("redstone_block", "レッドストーンブロック");
        m.put("echo_shard", "残響の欠片");
        m.put("glowstone_dust", "グロウストーンダスト");
        m.put("rabbit_foot", "ウサギの足");
        m.put("breeze_rod", "ブリーズロッド");
        m.put("sugar", "砂糖");
        m.put("ender_pearl", "エンダーパール");
        m.put("phantom_membrane", "ファントム被膜");
        m.put("prismarine_crystals", "プリズマリンクリスタル");
        m.put("copper_block", "銅ブロック");
        m.put("blue_ice", "青氷");
        m.put("lapis_block", "ラピスラズリブロック");
        m.put("experience_bottle", "エンチャントの瓶");
        m.put("dragon_breath", "ドラゴンブレス");
        m.put("blaze_powder", "ブレイズパウダー");
        m.put("glistering_melon_slice", "きらめくスイカの薄切り");
        m.put("ghast_tear", "ガストの涙");
        m.put("magma_cream", "マグマクリーム");
        m.put("pufferfish", "フグ");
        m.put("golden_carrot", "金のニンジン");
        m.put("spider_eye", "クモの目");
        m.put("turtle_helmet", "カメの甲羅");
        m.put("slime_block", "スライムブロック");
        m.put("cobweb", "クモの巣");
        m.put("stone", "石");
        m.put("fermented_spider_eye", "発酵したクモの目");
        m.put("redstone", "レッドストーン");
        m.put("gunpowder", "火薬");
        return Collections.unmodifiableMap(m);
    }
}
