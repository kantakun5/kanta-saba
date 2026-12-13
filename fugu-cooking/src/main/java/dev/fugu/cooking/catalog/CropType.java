package dev.fugu.cooking.catalog;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Six 3D custom crops grown on farmland (stages 0..3). */
public enum CropType {
    RICE("rice", "稲", "稲の種", IngredientId.RICE),
    TOMATO("tomato", "トマト", "トマトの種", IngredientId.TOMATO),
    ONION("onion", "たまねぎ", "たまねぎの種", IngredientId.ONION),
    CHILI("chili", "唐辛子", "唐辛子の種", IngredientId.CHILI),
    TEA_LEAF("tea_leaf", "茶葉", "茶葉の種", IngredientId.TEA_LEAF),
    HERB("herb", "香りハーブ", "香りハーブの種", IngredientId.HERB);

    public static final int MAX_STAGE = 3;

    private static final Map<String, CropType> BY_ID;

    static {
        Map<String, CropType> map = new LinkedHashMap<>();
        for (CropType value : values()) {
            map.put(value.id, value);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private final String id;
    private final String displayName;
    private final String seedDisplayName;
    private final IngredientId harvestIngredient;

    CropType(String id, String displayName, String seedDisplayName, IngredientId harvestIngredient) {
        this.id = id;
        this.displayName = displayName;
        this.seedDisplayName = seedDisplayName;
        this.harvestIngredient = harvestIngredient;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String seedDisplayName() {
        return seedDisplayName;
    }

    public IngredientId harvestIngredient() {
        return harvestIngredient;
    }

    public int maxStage() {
        return MAX_STAGE;
    }

    public String seedModelId() {
        return "seed_" + id;
    }

    public String stageModelId(int stage) {
        int clamped = Math.max(0, Math.min(MAX_STAGE, stage));
        return "crop_" + id + "_stage_" + clamped;
    }

    public static Optional<CropType> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.strip().toLowerCase(Locale.ROOT)));
    }
}
