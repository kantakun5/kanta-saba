package dev.fugu.cooking.catalog;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared ingredient sourcing guide (B-262): the single source of truth for how to obtain
 * the 12 crop seeds and the 36 gathered/crafted ingredients, used by the chest GUI, the
 * Companion snapshot and chat guides. Pure Java (no Bukkit types).
 */
public final class IngredientGuideCatalog {
    /** One guide row; {@code crop} rows are seeds, the rest are gathered ingredients. */
    public record GuideEntry(boolean crop, String id, String displayName) {}

    private IngredientGuideCatalog() {}

    /** All guide entries in display order: 12 crop seeds first, then 36 non-crop ingredients. */
    public static List<GuideEntry> guideEntries() {
        List<GuideEntry> out = new ArrayList<>(48);
        for (CropType crop : CropType.values()) {
            out.add(new GuideEntry(true, crop.id(), crop.seedDisplayName()));
        }
        for (IngredientId ing : nonCropIngredients()) {
            out.add(new GuideEntry(false, ing.id(), ing.displayName()));
        }
        return List.copyOf(out);
    }

    /** Non-crop (gathered/crafted) ingredients shown after the crop seeds (36 entries). */
    public static List<IngredientId> nonCropIngredients() {
        List<IngredientId> out = new ArrayList<>(36);
        for (IngredientId ing : IngredientId.values()) {
            if (!ing.isFromCrop()) {
                out.add(ing);
            }
        }
        return List.copyOf(out);
    }

    /** Alias kept for the pre-B-262 GUI wording. */
    public static List<IngredientId> guideGatheredIngredients() {
        return nonCropIngredients();
    }

    /** Sourcing text for one crop seed (drops plus the B-262 seed shop). */
    public static String seedSourceText(CropType crop) {
        return "入手: 雑草 (8%) / 成熟バニラ作物 (15%)、マロンの種ショップ 100C（解放後）";
    }

    /** Sourcing text for one ingredient; every ingredient has a concrete route. */
    public static String ingredientSourceText(IngredientId ing) {
        if (ing == null) {
            return "入手: 食材を集めて調理";
        }
        if (ing.isFromCrop()) {
            CropType crop = findCropFor(ing);
            String cropName = crop == null ? ing.displayName() : crop.displayName();
            return "入手: " + cropName + "を栽培して収穫（種は雑草 8% / 成熟バニラ作物 15% / マロンの種ショップ 100C）";
        }
        if (ing == IngredientId.AGED_CHEESE) {
            return "入手: 大釜へ「牛乳バケツ + 岩塩」を投入（空バケツ返却）";
        }
        for (RecipeMatcher.CauldronSubRecipe recipe : RecipeMatcher.cauldronSubRecipes()) {
            if (recipe.output() == ing) {
                List<String> names = new ArrayList<>();
                for (IngredientToken token : recipe.ingredients()) {
                    names.add(token.japaneseName());
                }
                return "入手: 大釜「" + String.join(" + ", names) + "」→ "
                        + ing.displayName() + " ×" + recipe.outputCount();
            }
        }
        return switch (ing) {
            case WAGYU_SIRLOIN -> "入手: ウシ / ムーシュルーム討伐ドロップ";
            case TONKOTSU_BACON -> "入手: ブタ / ホグリン討伐ドロップ";
            case ROCK_SALT -> "入手: 石・深層岩・銅鉱石の採掘（シルクタッチ除く）";
            case DASHI_KOMBU -> "入手: コンブ / 海草の採取ドロップ";
            case TRUFFLE -> "入手: キノコ / ポドゾルの採取（シルクタッチ除く）";
            case CHICKEN_THIGH -> "入手: 鶏討伐 12%（+Looting 2%/Lv）";
            case PORK_BELLY -> "入手: 豚/ホグリン討伐 8%（+Looting 2%/Lv）";
            case BEEF_TENDERLOIN -> "入手: 牛/ムーシュルーム討伐 6%（+Looting 1.5%/Lv）";
            case LAMB_CHOP -> "入手: 羊討伐 12%（+Looting 2%/Lv）";
            case SQUID_MEAT -> "入手: イカ討伐 20%（+Looting 2%/Lv）";
            case OCTOPUS -> "入手: ヒカリイカ討伐 15% / ドラウンド 6%";
            case SHRIMP -> "入手: ドラウンド 10% / ガーディアン 8%";
            case SCALLOP -> "入手: ガーディアン 15% / エルダー 50%";
            case CLAM -> "入手: 砂/砂利 採取 5%（+Fortune・上限9%）";
            case CRAB -> "入手: ドラウンド討伐 8%（+Looting 1.5%/Lv）";
            case SPINACH -> "入手: 草・シダ採取 5%";
            case BURDOCK -> "入手: 土/草ブロック 採取 4%";
            case LOTUS_ROOT -> "入手: 泥/粘土 採取 8%（+Fortune・上限12%）";
            case BAMBOO_SHOOT -> "入手: 竹 採取 4%（+Fortune・上限8%）";
            case SHIITAKE -> "入手: 茶色キノコ 採取 8%（トリュフとは別枠）";
            case ENOKI -> "入手: ポドゾル 採取 6%（トリュフとは別枠）";
            case MATSUTAKE -> "入手: 赤キノコ 採取 4%（トリュフとは別枠）";
            case STRAWBERRY -> "入手: スイートベリーの茂み 10%";
            case MIKAN -> "入手: 広葉樹の葉 採取 4%";
            case PEACH -> "入手: ジャングル/アカシア/サクラの葉 4%";
            case SESAME -> "入手: 草・シダ採取 4%";
            default -> "入手: 栽培して収穫";
        };
    }

    /** Safe sourcing text for any recipe token (fish/material/tag/seasoning included). */
    public static String tokenSourceText(IngredientToken token) {
        if (token == null) {
            return "入手: 食材を集めて調理";
        }
        return switch (token.kind()) {
            case INGREDIENT -> token.asIngredient()
                    .map(IngredientGuideCatalog::ingredientSourceText)
                    .orElseGet(() -> ingredientSourceText(IngredientId.byId(token.id()).orElse(null)));
            case CUSTOM_FISH -> "入手: 釣りで入手";
            case TAG -> tagSourceText(token);
            case MATERIAL -> materialSourceText(token);
            case SEASONING -> "入手: /cook shop のショップで購入";
            // B-251 精錬残滓: 対応ボスの生残滓を精錬したものだけがボス料理の材料になる。
            case BOSS_REFINED_RESIDUE -> token.asRefinedResidue()
                    .map(r -> "入手: 対応ボスの残滓「" + r.displayName() + "」を精錬した「" + r.refinedName() + "」")
                    .orElseGet(() -> "入手: ボス残滓の精錬品");
        };
    }

    private static String tagSourceText(IngredientToken token) {
        return switch (token.id()) {
            case IngredientToken.TAG_ANY_FISH -> "入手: 釣りで入手";
            case IngredientToken.TAG_ANY_BEEF -> "入手: ウシ / ムーシュルーム討伐ドロップ";
            case IngredientToken.TAG_ANY_MUSHROOM -> "入手: キノコの採取ドロップ";
            default -> "入手: 素材を集めて入手";
        };
    }

    private static String materialSourceText(IngredientToken token) {
        if (token.isFishLike()) {
            return "入手: 釣りで入手";
        }
        return switch (token.id()) {
            case "WHEAT" -> "入手: 小麦の栽培・収穫";
            case "CARROT", "POTATO", "BEETROOT" -> "入手: 畑で栽培して収穫";
            case "BROWN_MUSHROOM", "RED_MUSHROOM" -> "入手: キノコの採取";
            case "EGG" -> "入手: 鶏から回収（養鶏）";
            case "MILK_BUCKET" -> "入手: ウシから搾乳（バケツ）";
            case "SUGAR" -> "入手: サトウキビから精製";
            case "BREAD" -> "入手: 小麦からクラフト";
            case "BEEF", "COOKED_BEEF" -> "入手: ウシ / ムーシュルーム討伐・調理ドロップ";
            case "CHICKEN", "COOKED_CHICKEN" -> "入手: 鶏討伐・調理ドロップ";
            case "PORKCHOP", "COOKED_PORKCHOP" -> "入手: 豚 / ホグリン討伐・調理ドロップ";
            case "MUTTON", "COOKED_MUTTON" -> "入手: 羊討伐・調理ドロップ";
            case "SWEET_BERRIES" -> "入手: スイートベリーの茂み採取";
            case "GLOW_BERRIES" -> "入手: 青いベリー（グロウベリー）の茂み採取";
            case "APPLE" -> "入手: オーク / 黒オークの葉採取";
            case "GOLDEN_APPLE" -> "入手: 金リンゴのクラフト（リンゴ＋金塊）";
            case "ENCHANTED_GOLDEN_APPLE" -> "入手: 金リンゴ同士のクラフト（金のリンゴ＋金のリンゴ）";
            case "KELP", "DRIED_KELP" -> "入手: 海のコンブ採取";
            case "COCOA_BEANS" -> "入手: ジャングルのカカオ採取";
            case "HONEY_BOTTLE" -> "入手: 蜂の巣から回収";
            case "PUMPKIN" -> "入手: カボチャの栽培・採取";
            case "MELON_SLICE" -> "入手: スイカの栽培・採取";
            default -> "入手: 素材を集めて入手";
        };
    }

    private static CropType findCropFor(IngredientId ing) {
        for (CropType crop : CropType.values()) {
            if (crop.harvestIngredient() == ing) {
                return crop;
            }
        }
        return null;
    }
}
