package dev.fugu.cooking.visual;

import java.util.Locale;
import java.util.Optional;

/** B-240 octagonal vessel presets (8 kinds) shared by AI generation and the studio UI. */
public enum VesselPreset {
    BOARD("board", "木製ボード", "#8A5A33", "#6E4525", "",
            0.093, 0.093, 0.36, 0.85,
            "平木板: 座面y>=0.093, 範囲x∈[-0.36,0.36] z∈[-0.21,0.21], 上限y<=0.85"),
    PLATE("plate", "八角平皿", "#E6DFD3", "#B8AD9E", "",
            0.105, 0.105, 0.38, 0.85,
            "八角平皿: 座面y>=0.105, 内径r<=0.38, 上限y<=0.85"),
    RAMEN("ramen", "どんぶり", "#3F6FB5", "#2F5590", "#C46B2B",
            0.325, 0.340, 0.36, 0.88,
            "どんぶり: スープ面y>=0.325(縁0.340), 内径r<=0.36, 上限y<=0.88(海苔等は縁に立てかけ可)"),
    SKILLET("skillet", "スキレット", "#2B2B2E", "#17171A", "#C45A28",
            0.135, 0.145, 0.33, 0.85,
            "スキレット: ソース面y>=0.135(縁0.145), 内径r<=0.33(柄は+X側), 上限y<=0.85"),
    DONABE("donabe", "土鍋", "#6B4A35", "#4E3524", "#D98E4A",
            0.275, 0.300, 0.34, 0.88,
            "土鍋: 出汁面y>=0.275(縁0.300), 内径r<=0.34, 上限y<=0.88"),
    CAULDRON("cauldron", "大釜", "#232326", "#111113", "#B55A30",
            0.395, 0.420, 0.36, 0.88,
            "大釜: 液面y>=0.395(縁0.420), 内径r<=0.36, 上限y<=0.88"),
    PARFAIT("parfait", "パフェグラス", "#DCEFF5", "#A9CDD8", "#E58BB1",
            0.360, 0.450, 0.24, 0.92,
            "パフェグラス: 内層上端y>=0.360・口縁y>=0.425(縁0.450), 口内径r<=0.24, 上限y<=0.92(グラス内層0.36〜0.43＋口縁上0.43〜0.90へ高く盛る)"),
    NONE("none", "器なし", "", "", "",
            0.000, 0.000, 0.42, 0.88,
            "器なし: 地面y>=0.000, 半径r<=0.42, 上限y<=0.88");

    private final String id;
    private final String displayName;
    private final String defaultVesselColor;
    private final String defaultRimColor;
    private final String defaultFillColor;
    private final double foodFloorY;
    private final double rimTopY;
    private final double innerRadius;
    private final double maxTopY;
    private final String geometryHint;

    VesselPreset(
            String id,
            String displayName,
            String vesselColor,
            String rimColor,
            String fillColor,
            double foodFloorY,
            double rimTopY,
            double innerRadius,
            double maxTopY,
            String geometryHint) {
        this.id = id;
        this.displayName = displayName;
        this.defaultVesselColor = vesselColor;
        this.defaultRimColor = rimColor;
        this.defaultFillColor = fillColor;
        this.foodFloorY = foodFloorY;
        this.rimTopY = rimTopY;
        this.innerRadius = innerRadius;
        this.maxTopY = maxTopY;
        this.geometryHint = geometryHint;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String defaultVesselColor() {
        return defaultVesselColor;
    }

    public String defaultRimColor() {
        return defaultRimColor;
    }

    public String defaultFillColor() {
        return defaultFillColor;
    }

    public double foodFloorY() {
        return foodFloorY;
    }

    public double rimTopY() {
        return rimTopY;
    }

    public double innerRadius() {
        return innerRadius;
    }

    public double maxTopY() {
        return maxTopY;
    }

    public String geometryHint() {
        return geometryHint;
    }

    /** Returns a single-line prompt geometry specification for AI dish generation. */
    public String promptGeometrySpec() {
        return String.format(
                Locale.ROOT,
                "%s (%s) [foodFloorY=%.3f, rimTopY=%.3f, innerRadius=%.2f, maxTopY=%.2f]: %s",
                id, displayName, foodFloorY, rimTopY, innerRadius, maxTopY, geometryHint);
    }

    public static Optional<VesselPreset> byId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.strip().toLowerCase(Locale.ROOT);
        for (VesselPreset p : values()) {
            if (p.id.equals(norm) || p.name().toLowerCase(Locale.ROOT).equals(norm)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    /** Normalizes any input to a preset; unknown/blank input falls back to {@link #PLATE}. */
    public static VesselPreset normalize(String raw) {
        return byId(raw).orElse(PLATE);
    }
}
