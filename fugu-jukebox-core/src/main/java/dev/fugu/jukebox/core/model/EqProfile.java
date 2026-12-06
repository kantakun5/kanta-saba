package dev.fugu.jukebox.core.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable 10-band parametric EQ profile.
 */
public record EqProfile(
        String id,
        String name,
        boolean builtIn,
        double preampDb,
        List<EqBand> bands
) {
    public static final int BAND_COUNT = 10;
    public static final double MIN_PREAMP_DB = -6.0;
    public static final double MAX_PREAMP_DB = 6.0;

    public EqProfile {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (!Double.isFinite(preampDb)) {
            throw new IllegalArgumentException("preampDb must be finite: " + preampDb);
        }
        preampDb = Math.max(MIN_PREAMP_DB, Math.min(MAX_PREAMP_DB, preampDb));
        Objects.requireNonNull(bands, "bands");
        if (bands.size() != BAND_COUNT) {
            throw new IllegalArgumentException("bands must contain exactly " + BAND_COUNT + " elements, got " + bands.size());
        }
        List<EqBand> copy = new ArrayList<>(BAND_COUNT);
        for (EqBand band : bands) {
            Objects.requireNonNull(band, "band element must not be null");
            copy.add(new EqBand(band.freqHz(), band.gainDb(), band.q(), band.type()));
        }
        bands = List.copyOf(copy);
    }

    public EqProfile withBand(int index, EqBand band) {
        if (index < 0 || index >= BAND_COUNT) {
            throw new IndexOutOfBoundsException("band index out of range [0, 9]: " + index);
        }
        Objects.requireNonNull(band, "band");
        List<EqBand> updated = new ArrayList<>(bands);
        updated.set(index, band);
        return new EqProfile(id, name, builtIn, preampDb, updated);
    }

    public EqProfile withPreamp(double newPreampDb) {
        return new EqProfile(id, name, builtIn, newPreampDb, bands);
    }

    public EqProfile withName(String newName) {
        return new EqProfile(id, newName, builtIn, preampDb, bands);
    }

    /**
     * Produces an independent non-built-in deep copy with the given id and display name.
     */
    public EqProfile asCustomCopy(String newId, String newName) {
        return new EqProfile(newId, newName, false, preampDb, bands);
    }

    public boolean isFlat() {
        if (Math.abs(preampDb) > 1e-9) {
            return false;
        }
        for (EqBand band : bands) {
            if (Math.abs(band.gainDb()) > 1e-9) {
                return false;
            }
        }
        return true;
    }
}
