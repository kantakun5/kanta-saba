package dev.fugu.cooking.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Nine 3D vessel types for AI-created dishes (with mid/low variants for platter). */
public enum AiVesselType {
    BOWL("bowl", "vessel_bowl", "小鉢・どんぶり"),
    RAMEN("ramen", "vessel_ramen", "ラーメン丼"),
    SKILLET_PLATE("skillet_plate", "vessel_skillet_plate", "鉄板プレート"),
    DONABE("donabe", "vessel_donabe", "土鍋"),
    FUNAMORI("funamori", "vessel_funamori", "舟盛り"),
    DESSERT("dessert", "vessel_dessert", "デザート皿"),
    DRINK("drink", "vessel_drink", "ドリンクグラス"),
    PLATTER("platter", "vessel_platter", "大皿盛り"),
    BIZARRE("bizarre", "vessel_bizarre", "珍味プレート");

    private static final Map<String, AiVesselType> BY_ID;

    static {
        Map<String, AiVesselType> m = new LinkedHashMap<>();
        for (AiVesselType v : values()) {
            m.put(v.id, v);
        }
        BY_ID = Collections.unmodifiableMap(m);
    }

    private final String id;
    private final String modelId;
    private final String displayName;

    AiVesselType(String id, String modelId, String displayName) {
        this.id = id;
        this.modelId = modelId;
        this.displayName = displayName;
    }

    public String id() {
        return id;
    }

    public String modelId() {
        return modelId;
    }

    public String displayName() {
        return displayName;
    }

    public boolean isPlatter() {
        return this == PLATTER;
    }

    public String feastModelId(int servingsLeft, int maxServings) {
        if (this != PLATTER) {
            return modelId;
        }
        int max = Math.max(1, maxServings);
        int left = Math.max(0, servingsLeft);
        int pct = (left * 100) / max;
        if (pct > 66) {
            return "vessel_platter";
        }
        if (pct > 33) {
            return "vessel_platter_mid";
        }
        return "vessel_platter_low";
    }

    public static AiVesselType fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return BOWL;
        }
        return BY_ID.getOrDefault(raw.strip().toLowerCase(Locale.ROOT), BOWL);
    }
}
