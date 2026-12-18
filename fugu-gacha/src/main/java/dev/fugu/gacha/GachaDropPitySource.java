package dev.fugu.gacha;

import java.util.Locale;

/** B-248 drop pity sources (design contract 5). Persisted as {@link #name()} in ledger rows. */
public enum GachaDropPitySource {
    CHEST(10),
    SILK(10),
    FISHING(50),
    CRAZY_MOB(10),
    SLOT(35);

    private final int defaultThreshold;

    GachaDropPitySource(int defaultThreshold) {
        this.defaultThreshold = defaultThreshold;
    }

    /** Stable ledger {@code source_id}. */
    public String sourceId() {
        return name();
    }

    /** Threshold when no luck snapshot applies. FISHING uses the closed-water maximum 50. */
    public int defaultThreshold() {
        return defaultThreshold;
    }

    public static GachaDropPitySource fromId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("empty drop pity source");
        }
        try {
            return valueOf(id.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("unknown drop pity source: " + id, ex);
        }
    }

    public static boolean isValidId(String id) {
        if (id == null) {
            return false;
        }
        for (GachaDropPitySource source : values()) {
            if (source.name().equalsIgnoreCase(id.trim())) {
                return true;
            }
        }
        return false;
    }
}
