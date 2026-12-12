package dev.fugu.lounge.cointoss;

import java.util.Locale;
import java.util.Optional;

/**
 * Match format for Coin Toss duels.
 */
public enum CoinTossFormat {
    BO1(1, 1, "1本勝負 (BO1)"),
    BO3(2, 3, "2勝先取 (BO3)");

    private final int winsRequired;
    private final int maxRounds;
    private final String labelJa;

    CoinTossFormat(int winsRequired, int maxRounds, String labelJa) {
        this.winsRequired = winsRequired;
        this.maxRounds = maxRounds;
        this.labelJa = labelJa;
    }

    public int winsRequired() {
        return winsRequired;
    }

    public int maxRounds() {
        return maxRounds;
    }

    public String labelJa() {
        return labelJa;
    }

    public CoinTossFormat next() {
        return this == BO1 ? BO3 : BO1;
    }

    public static Optional<CoinTossFormat> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "1", "bo1", "single", "one", "1本", "1本勝負" -> Optional.of(BO1);
            case "3", "bo3", "best3", "three", "3本", "2勝先取", "3本勝負" -> Optional.of(BO3);
            default -> Optional.empty();
        };
    }
}
