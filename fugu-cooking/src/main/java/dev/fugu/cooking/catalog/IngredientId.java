package dev.fugu.cooking.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Custom cooking ingredients (6 crop-derived + 6 gathered/crafted). */
public enum IngredientId {
    RICE("rice", "お米", true, FoodGroup.GRAIN),
    TOMATO("tomato", "トマト", true, FoodGroup.VEGGIE),
    ONION("onion", "たまねぎ", true, FoodGroup.VEGGIE),
    CHILI("chili", "唐辛子", true, FoodGroup.SPICE),
    TEA_LEAF("tea_leaf", "茶葉", true, FoodGroup.HERB),
    HERB("herb", "香りハーブ", true, FoodGroup.HERB),
    WAGYU_SIRLOIN("wagyu_sirloin", "和牛サーロイン", false, FoodGroup.MEAT),
    TONKOTSU_BACON("tonkotsu_bacon", "豚骨ベーコン", false, FoodGroup.MEAT),
    ROCK_SALT("rock_salt", "岩塩", false, FoodGroup.MINERAL),
    DASHI_KOMBU("dashi_kombu", "だし昆布", false, FoodGroup.SEAFOOD),
    TRUFFLE("truffle", "香りトリュフ", false, FoodGroup.MUSHROOM),
    AGED_CHEESE("aged_cheese", "熟成チーズ", false, FoodGroup.DAIRY);

    public enum FoodGroup {
        GRAIN,
        VEGGIE,
        SPICE,
        HERB,
        MEAT,
        MINERAL,
        SEAFOOD,
        MUSHROOM,
        DAIRY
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
