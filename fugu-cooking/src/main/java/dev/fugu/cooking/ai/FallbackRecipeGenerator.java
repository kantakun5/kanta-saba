package dev.fugu.cooking.ai;

import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic Japanese local fallback generator for offline, timeout, or quota-exceeded cases.
 */
public final class FallbackRecipeGenerator {
    private FallbackRecipeGenerator() {}

    public static CookingAiClient.GeneratedDraft generateRecipe(AiRecipeRequest req) {
        Objects.requireNonNull(req, "req");
        List<IngredientToken> ingredients = req.ingredients();
        String lead = ingredients.isEmpty() ? "まかない" : ingredients.get(0).japaneseName();
        String second = ingredients.size() > 1 ? ingredients.get(1).japaneseName() : "";

        if (req.bizarreDetected()) {
            String name = clampName("珍味・" + lead + "の闇鍋");
            String comment = clampComment("覚悟を決めて一口食べれば意外とクセになる不思議な珍味");
            return new CookingAiClient.GeneratedDraft(name, comment, 1, AiVesselType.BIZARRE, true);
        }

        int hashSeed = Math.abs(req.comboHash().hashCode());
        int fishCount = 0;
        int sweetCount = 0;
        int meatCount = 0;
        boolean hasWheat = false;
        boolean hasLiquid = false;
        for (IngredientToken t : ingredients) {
            if (t.isFishLike()) fishCount++;
            if (t.isBeefLike() || "PORKCHOP".equals(t.id()) || "CHICKEN".equals(t.id())
                    || "tonkotsu_bacon".equals(t.id())) meatCount++;
            if ("SUGAR".equals(t.id()) || "HONEY_BOTTLE".equals(t.id())
                    || "SWEET_BERRIES".equals(t.id()) || "GLOW_BERRIES".equals(t.id())
                    || "APPLE".equals(t.id())) sweetCount++;
            if ("WHEAT".equals(t.id())) hasWheat = true;
            if ("MILK_BUCKET".equals(t.id()) || "HONEY_BOTTLE".equals(t.id())
                    || "tea_leaf".equals(t.id())) hasLiquid = true;
        }

        AiVesselType vessel;
        if (fishCount >= 2) {
            vessel = AiVesselType.FUNAMORI;
        } else if (hasWheat && (fishCount > 0 || meatCount > 0) && req.station() == DishStation.CAULDRON) {
            vessel = AiVesselType.RAMEN;
        } else if (sweetCount >= 2 && hasLiquid && fishCount == 0 && meatCount == 0) {
            vessel = req.station() == DishStation.CAULDRON ? AiVesselType.DRINK : AiVesselType.DESSERT;
        } else if (sweetCount >= 1 && fishCount == 0 && meatCount == 0) {
            vessel = AiVesselType.DESSERT;
        } else if (ingredients.size() >= 4) {
            vessel = AiVesselType.PLATTER;
        } else if (req.station() == DishStation.SKILLET) {
            vessel = AiVesselType.SKILLET_PLATE;
        } else {
            vessel = (hashSeed % 2 == 0) ? AiVesselType.DONABE : AiVesselType.BOWL;
        }

        String suffix = switch (vessel) {
            case RAMEN -> "特製ラーメン";
            case FUNAMORI -> "海鮮盛り";
            case DESSERT -> "スイーツプレート";
            case DRINK -> "特製ドリンク";
            case PLATTER -> "ごちそう盛り";
            case SKILLET_PLATE -> "香ばしグリル";
            case DONABE -> "ほっこり鍋";
            default -> "まかない膳";
        };
        String name = second.isEmpty()
                ? clampName(lead + "の" + suffix)
                : clampName(lead + "と" + second + "の" + suffix);

        int synergy = Math.max(2, Math.min(5, 2 + (ingredients.size() >= 3 ? 1 : 0) + (hashSeed % 2)));
        String comment = switch (vessel) {
            case SKILLET_PLATE -> clampComment("鉄フライパンの香ばしさが素材の旨みを引き立てる一皿");
            case FUNAMORI -> clampComment("海の幸の風味が口いっぱいに広がる贅沢な仕上がり");
            case DESSERT, DRINK -> clampComment("やさしい甘さと香りが疲れを癒やす特別な味わい");
            default -> clampComment("素材の持ち味がじんわり溶け合う心温まる創作料理");
        };
        return new CookingAiClient.GeneratedDraft(name, comment, synergy, vessel, false);
    }

    public static AiChefSuggestion suggest(List<IngredientToken> heldTokens) {
        if (heldTokens == null || heldTokens.isEmpty()) {
            return new AiChefSuggestion(
                    "まずは食材を集めよう",
                    "お米やだし昆布、お肉や魚を大釜やフライパンに入れると創作料理が生まれます",
                    List.of(IngredientId.RICE.displayName(), IngredientId.DASHI_KOMBU.displayName()),
                    "",
                    false);
        }
        DishDefinition bestDish = null;
        int bestOverlap = 0;
        for (DishDefinition dish : DishCatalog.allDishes()) {
            int overlap = 0;
            for (IngredientToken req : dish.ingredients()) {
                if (heldTokens.stream().anyMatch(req::matches)) {
                    overlap++;
                }
            }
            if (overlap > bestOverlap) {
                bestOverlap = overlap;
                bestDish = dish;
            }
        }
        if (bestDish != null && bestOverlap > 0) {
            List<String> missing = new ArrayList<>();
            for (IngredientToken req : bestDish.ingredients()) {
                boolean has = heldTokens.stream().anyMatch(req::matches);
                if (!has) {
                    missing.add(req.japaneseName());
                }
            }
            String advice = missing.isEmpty()
                    ? bestDish.preferredStation().displayName() + "で今すぐ「" + bestDish.displayName() + "」が作れます"
                    : "あと「" + String.join("・", missing) + "」を足すと" + bestDish.displayName() + "が完成します";
            return new AiChefSuggestion(
                    clampName("おすすめ: " + bestDish.displayName()),
                    clampComment(advice),
                    missing,
                    bestDish.id(),
                    false);
        }
        String lead = heldTokens.get(0).japaneseName();
        return new AiChefSuggestion(
                clampName(lead + "のアレンジ創作"),
                clampComment(lead + "を大釜かフライパンで調理すると限定AIレシピになります"),
                List.of(),
                "",
                false);
    }

    private static String clampName(String s) {
        return s.length() <= 22 ? s : s.substring(0, 22);
    }

    private static String clampComment(String s) {
        return s.length() <= 60 ? s : s.substring(0, 60);
    }
}
