package dev.fugu.cooking.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Custom cooking ingredients: 12 crop-derived (6 existing + 6 B-253) and 36 gathered/crafted
 * (6 existing + 30 B-253 non-crop). Total 48.
 */
public enum IngredientId {
    RICE("rice", "お米", true, FoodGroup.GRAIN),
    TOMATO("tomato", "トマト", true, FoodGroup.VEGGIE),
    ONION("onion", "たまねぎ", true, FoodGroup.VEGGIE),
    CHILI("chili", "唐辛子", true, FoodGroup.SPICE),
    TEA_LEAF("tea_leaf", "茶葉", true, FoodGroup.HERB),
    HERB("herb", "香りハーブ", true, FoodGroup.HERB),
    // B-253 new crops (crop-derived).
    NEGI("negi", "ねぎ", true, FoodGroup.VEGGIE),
    DAIKON("daikon", "だいこん", true, FoodGroup.VEGGIE),
    CABBAGE("cabbage", "キャベツ", true, FoodGroup.VEGGIE),
    SWEET_POTATO("sweet_potato", "さつまいも", true, FoodGroup.GRAIN),
    SOYBEAN("soybean", "大豆", true, FoodGroup.GRAIN),
    GARLIC("garlic", "にんにく", true, FoodGroup.VEGGIE),
    WAGYU_SIRLOIN("wagyu_sirloin", "和牛サーロイン", false, FoodGroup.MEAT),
    TONKOTSU_BACON("tonkotsu_bacon", "豚骨ベーコン", false, FoodGroup.MEAT),
    ROCK_SALT("rock_salt", "岩塩", false, FoodGroup.MINERAL),
    DASHI_KOMBU("dashi_kombu", "だし昆布", false, FoodGroup.SEAFOOD),
    TRUFFLE("truffle", "香りトリュフ", false, FoodGroup.MUSHROOM),
    AGED_CHEESE("aged_cheese", "熟成チーズ", false, FoodGroup.DAIRY),
    // B-253 new non-crop ingredients: meat.
    CHICKEN_THIGH("chicken_thigh", "鶏もも肉", false, FoodGroup.MEAT),
    PORK_BELLY("pork_belly", "豚バラ肉", false, FoodGroup.MEAT),
    BEEF_TENDERLOIN("beef_tenderloin", "牛ヒレ肉", false, FoodGroup.MEAT),
    LAMB_CHOP("lamb_chop", "ラム肉", false, FoodGroup.MEAT),
    // B-253 new non-crop ingredients: seafood.
    SQUID_MEAT("squid_meat", "いか", false, FoodGroup.SEAFOOD),
    OCTOPUS("octopus", "たこ", false, FoodGroup.SEAFOOD),
    SHRIMP("shrimp", "えび", false, FoodGroup.SEAFOOD),
    SCALLOP("scallop", "ほたて", false, FoodGroup.SEAFOOD),
    CLAM("clam", "あさり", false, FoodGroup.SEAFOOD),
    CRAB("crab", "カニ", false, FoodGroup.SEAFOOD),
    // B-253 new non-crop ingredients: vegetables and mushrooms.
    SPINACH("spinach", "ほうれん草", false, FoodGroup.VEGGIE),
    BURDOCK("burdock", "ごぼう", false, FoodGroup.VEGGIE),
    LOTUS_ROOT("lotus_root", "れんこん", false, FoodGroup.VEGGIE),
    BAMBOO_SHOOT("bamboo_shoot", "たけのこ", false, FoodGroup.VEGGIE),
    SHIITAKE("shiitake", "しいたけ", false, FoodGroup.MUSHROOM),
    ENOKI("enoki", "えのきたけ", false, FoodGroup.MUSHROOM),
    MATSUTAKE("matsutake", "まつたけ", false, FoodGroup.MUSHROOM),
    // B-253 new non-crop ingredients: fruit.
    STRAWBERRY("strawberry", "いちご", false, FoodGroup.FRUIT),
    MIKAN("mikan", "みかん", false, FoodGroup.FRUIT),
    PEACH("peach", "もも", false, FoodGroup.FRUIT),
    // B-253 new non-crop ingredients: dairy and cauldron-crafted staples/seasonings.
    FRESH_CREAM("fresh_cream", "生クリーム", false, FoodGroup.DAIRY),
    BUTTER("butter", "バター", false, FoodGroup.DAIRY),
    YOGURT("yogurt", "ヨーグルト", false, FoodGroup.DAIRY),
    SOY_SAUCE("soy_sauce", "しょうゆ", false, FoodGroup.SPICE),
    MISO("miso", "みそ", false, FoodGroup.SPICE),
    MIRIN("mirin", "みりん", false, FoodGroup.SPICE),
    TOFU("tofu", "とうふ", false, FoodGroup.GRAIN),
    FLOUR("flour", "小麦粉", false, FoodGroup.GRAIN),
    PANKO("panko", "パン粉", false, FoodGroup.GRAIN),
    SESAME("sesame", "ごま", false, FoodGroup.SPICE);

    public enum FoodGroup {
        GRAIN,
        VEGGIE,
        SPICE,
        HERB,
        MEAT,
        MINERAL,
        SEAFOOD,
        MUSHROOM,
        DAIRY,
        FRUIT
    }

    private static final Map<String, IngredientId> BY_ID;

    static {
        Map<String, IngredientId> map = new LinkedHashMap<>();
        for (IngredientId value : values()) {
            map.put(value.id, value);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private final String id;
    private final String displayName;
    private final boolean fromCrop;
    private final FoodGroup foodGroup;

    IngredientId(String id, String displayName, boolean fromCrop, FoodGroup foodGroup) {
        this.id = id;
        this.displayName = displayName;
        this.fromCrop = fromCrop;
        this.foodGroup = foodGroup;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public boolean isFromCrop() {
        return fromCrop;
    }

    public FoodGroup foodGroup() {
        return foodGroup;
    }

    public String modelId() {
        return "ing_" + id;
    }

    public String token() {
        return "ing:" + id;
    }

    public static Optional<IngredientId> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String norm = id.strip().toLowerCase(Locale.ROOT);
        if (norm.startsWith("ing:")) {
            norm = norm.substring(4);
        }
        return Optional.ofNullable(BY_ID.get(norm));
    }
}
