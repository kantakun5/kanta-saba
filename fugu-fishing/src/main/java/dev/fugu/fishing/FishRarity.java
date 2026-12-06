package dev.fugu.fishing;

import java.util.Locale;
import java.util.Optional;

/**
 * Rarity tiers for custom fish, defining base drop weights, tournament points,
 * minigame triggers, and display styling.
 */
public enum FishRarity {
    COMMON(52.0, 1, false, "コモン", "§f"),
    UNCOMMON(27.0, 3, false, "アンコモン", "§a"),
    RARE(14.0, 8, true, "レア", "§9"),
    EPIC(5.5, 20, true, "エピック", "§5"),
    LEGENDARY(1.5, 50, true, "レジェンダリー", "§6");

    private final double baseWeightPct;
    private final int points;
    private final boolean minigameRequired;
    private final String jaLabel;
    private final String colorCode;

    FishRarity(
            double baseWeightPct,
            int points,
            boolean minigameRequired,
            String jaLabel,
            String colorCode) {
        this.baseWeightPct = baseWeightPct;
        this.points = points;
        this.minigameRequired = minigameRequired;
        this.jaLabel = jaLabel;
        this.colorCode = colorCode;
    }

    public double baseWeightPct() {
        return baseWeightPct;
    }

    public int points() {
        return points;
    }

    public boolean minigameRequired() {
        return minigameRequired;
    }

    public String jaLabel() {
        return jaLabel;
    }

    public String colorCode() {
        return colorCode;
    }

    public boolean isRareOrAbove() {
        return this == RARE || this == EPIC || this == LEGENDARY;
    }

    public static Optional<FishRarity> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(FishRarity.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
