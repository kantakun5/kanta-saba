package dev.fugu.jukebox.core.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Eight immutable built-in 10-band EQ profiles.
 */
public final class DefaultEqProfiles {
    private static final double[] STANDARD_FREQUENCIES = {
            32.0, 64.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0
    };
    private static final double SHELF_Q = 0.7071067811865476;
    private static final double PEAKING_Q = 1.4;

    public static final EqProfile FLAT = build(
            "flat", "Flat", 0.0,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0
    );

    public static final EqProfile BASS_BOOST = build(
            "bass_boost", "Bass Boost", -1.5,
            5.0, 4.5, 3.0, 1.5, 0.0, 0.0, 0.0, 0.5, 1.0, 1.0
    );

    public static final EqProfile VOCAL_CLEAR = build(
            "vocal_clear", "Vocal Clear", -1.0,
            -2.0, -1.5, -1.0, 0.0, 1.5, 3.0, 3.5, 2.5, 1.0, 0.0
    );

    public static final EqProfile LOFI_WARM = build(
            "lofi_warm", "Lo-Fi Warm", -0.5,
            2.5, 3.0, 2.0, 1.5, 0.5, -0.5, -1.5, -3.0, -4.5, -6.0
    );

    public static final EqProfile CLUB_EDM = build(
            "club_edm", "Club / EDM", -2.0,
            5.5, 5.0, 3.0, 0.5, -1.5, -1.0, 1.0, 2.5, 3.5, 4.0
    );

    public static final EqProfile ACOUSTIC = build(
            "acoustic", "Acoustic", -0.5,
            1.5, 1.5, 1.0, 0.5, 0.0, 0.5, 1.5, 2.0, 2.5, 1.5
    );

    public static final EqProfile TREBLE_SPARKLE = build(
            "treble_sparkle", "Treble Sparkle", -1.5,
            -1.0, -0.5, 0.0, 0.0, 0.0, 0.5, 1.5, 3.0, 4.5, 5.5
    );

    public static final EqProfile LATE_NIGHT = build(
            "late_night", "Late Night", -2.0,
            -4.0, -3.0, -1.5, 0.5, 1.5, 2.0, 1.5, 0.5, -1.5, -2.5
    );

    public static final List<EqProfile> ALL = List.of(
            FLAT,
            BASS_BOOST,
            VOCAL_CLEAR,
            LOFI_WARM,
            CLUB_EDM,
            ACOUSTIC,
            TREBLE_SPARKLE,
            LATE_NIGHT
    );

    public static final Map<String, EqProfile> BY_ID;

    static {
        Map<String, EqProfile> map = new LinkedHashMap<>();
        for (EqProfile profile : ALL) {
            map.put(profile.id(), profile);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private DefaultEqProfiles() {
    }

    public static double[] standardFrequencies() {
        return STANDARD_FREQUENCIES.clone();
    }

    public static Optional<EqProfile> findById(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id));
    }

    public static boolean isBuiltInId(String id) {
        return id != null && BY_ID.containsKey(id);
    }

    private static EqProfile build(String id, String name, double preampDb, double... gainsDb) {
        if (gainsDb.length != EqProfile.BAND_COUNT) {
            throw new IllegalArgumentException("Expected 10 band gains");
        }
        List<EqBand> bands = new ArrayList<>(EqProfile.BAND_COUNT);
        for (int i = 0; i < EqProfile.BAND_COUNT; i++) {
            EqBand.FilterType type;
            double q;
            if (i == 0) {
                type = EqBand.FilterType.LOW_SHELF;
                q = SHELF_Q;
            } else if (i == EqProfile.BAND_COUNT - 1) {
                type = EqBand.FilterType.HIGH_SHELF;
                q = SHELF_Q;
            } else {
                type = EqBand.FilterType.PEAKING;
                q = PEAKING_Q;
            }
            bands.add(new EqBand(STANDARD_FREQUENCIES[i], gainsDb[i], q, type));
        }
        return new EqProfile(id, name, true, preampDb, bands);
    }
}
