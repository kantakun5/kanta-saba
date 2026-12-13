package dev.fugu.cooking.visual;

import java.util.Locale;
import java.util.Optional;

/** B-240 octagonal vessel presets (8 kinds) shared by AI generation and the studio UI. */
public enum VesselPreset {
    BOARD("board", "木製ボード", "#8A5A33", "#6E4525", ""),
    PLATE("plate", "八角平皿", "#E6DFD3", "#B8AD9E", ""),
    RAMEN("ramen", "どんぶり", "#3F6FB5", "#2F5590", "#C46B2B"),
    SKILLET("skillet", "スキレット", "#2B2B2E", "#17171A", "#C45A28"),
    DONABE("donabe", "土鍋", "#6B4A35", "#4E3524", "#D98E4A"),
    CAULDRON("cauldron", "大釜", "#232326", "#111113", "#B55A30"),
    PARFAIT("parfait", "パフェグラス", "#DCEFF5", "#A9CDD8", "#E58BB1"),
    NONE("none", "器なし", "", "", "");

    private final String id;
    private final String displayName;
    private final String defaultVesselColor;
    private final String defaultRimColor;
    private final String defaultFillColor;

    VesselPreset(String id, String displayName, String vesselColor, String rimColor, String fillColor) {
        this.id = id;
        this.displayName = displayName;
        this.defaultVesselColor = vesselColor;
        this.defaultRimColor = rimColor;
        this.defaultFillColor = fillColor;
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
