package dev.fugu.lounge.cointoss;

import java.util.Locale;
import java.util.Optional;

/**
 * Face of the 3D Fugu Lounge toss coin.
 */
public enum CoinSide {
    HEADS("表", "表 (黄金フグ)", "HEADS"),
    TAILS("裏", "裏 (銀月)", "TAILS");

    private final String shortJa;
    private final String labelJa;
    private final String english;

    CoinSide(String shortJa, String labelJa, String english) {
        this.shortJa = shortJa;
        this.labelJa = labelJa;
        this.english = english;
    }

    public String shortJa() {
        return shortJa;
    }

    public String labelJa() {
        return labelJa;
    }

    public String english() {
        return english;
    }

    public CoinSide opposite() {
        return this == HEADS ? TAILS : HEADS;
    }

    public static Optional<CoinSide> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "heads", "head", "h", "表", "おもて", "omote", "sun", "gold", "fugu" -> Optional.of(HEADS);
            case "tails", "tail", "t", "裏", "うら", "ura", "moon", "silver" -> Optional.of(TAILS);
            default -> Optional.empty();
        };
    }
}
