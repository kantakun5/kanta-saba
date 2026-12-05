package dev.fugu.market;

import java.util.Locale;

/** Macro market regime for fictional stocks. Persisted in SQLite {@code meta}. */
public enum MarketRegime {
    BULL("好況", 4, 90, 120),
    NORMAL("平常", 0, 100, 100),
    BEAR("調整", -4, 125, 75);

    private final String label;
    private final int driftBps;
    private final int volatilityPercent;
    private final int dividendPercent;

    MarketRegime(String label, int driftBps, int volatilityPercent, int dividendPercent) {
        this.label = label;
        this.driftBps = driftBps;
        this.volatilityPercent = volatilityPercent;
        this.dividendPercent = dividendPercent;
    }

    public String label() {
        return label;
    }

    /** Mild per-tick drift in bps when random noise is enabled. */
    public int driftBps() {
        return driftBps;
    }

    /** Multiplier (%) applied to random noise amplitude. */
    public int volatilityPercent() {
        return volatilityPercent;
    }

    /** Multiplier (%) applied to daily dividend yield. */
    public int dividendPercent() {
        return dividendPercent;
    }

    public static MarketRegime parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return NORMAL;
        }
        try {
            return MarketRegime.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return NORMAL;
        }
    }
}
