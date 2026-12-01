package dev.fugu.jukebox.core.model;

import java.util.Objects;

/**
 * Single immutable parametric EQ band specification.
 */
public record EqBand(
        double freqHz,
        double gainDb,
        double q,
        FilterType type
) {
    public static final double MIN_FREQ_HZ = 20.0;
    public static final double MAX_FREQ_HZ = 20000.0;
    public static final double MIN_GAIN_DB = -12.0;
    public static final double MAX_GAIN_DB = 12.0;
    public static final double MIN_Q = 0.3;
    public static final double MAX_Q = 4.0;

    public enum FilterType {
        LOW_SHELF,
        PEAKING,
        HIGH_SHELF
    }

    public EqBand {
        if (!Double.isFinite(freqHz)) {
            throw new IllegalArgumentException("freqHz must be finite: " + freqHz);
        }
        if (!Double.isFinite(gainDb)) {
            throw new IllegalArgumentException("gainDb must be finite: " + gainDb);
        }
        if (!Double.isFinite(q)) {
            throw new IllegalArgumentException("q must be finite: " + q);
        }
        Objects.requireNonNull(type, "type");
        freqHz = clamp(freqHz, MIN_FREQ_HZ, MAX_FREQ_HZ);
        gainDb = clamp(gainDb, MIN_GAIN_DB, MAX_GAIN_DB);
        q = clamp(q, MIN_Q, MAX_Q);
    }

    public EqBand withGainDb(double newGainDb) {
        return new EqBand(freqHz, newGainDb, q, type);
    }

    public EqBand withQ(double newQ) {
        return new EqBand(freqHz, gainDb, newQ, type);
    }

    public EqBand withType(FilterType newType) {
        return new EqBand(freqHz, gainDb, q, newType);
    }

    public EqBand withParams(double newGainDb, double newQ, FilterType newType) {
        return new EqBand(freqHz, newGainDb, newQ, newType != null ? newType : type);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
