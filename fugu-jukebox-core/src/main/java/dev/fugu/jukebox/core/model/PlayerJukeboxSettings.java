package dev.fugu.jukebox.core.model;

/**
 * Per-player persisted jukebox settings.
 */
public record PlayerJukeboxSettings(
        double ownVolume,
        double othersVolume,
        long volumeRevision,
        PlayerEqState eq,
        boolean mobHeadbangEnabled,
        boolean allowSyncListen
) {
    public static final double DEFAULT_OWN_VOLUME = 1.0;
    public static final double DEFAULT_OTHERS_VOLUME = 0.7;
    public static final boolean DEFAULT_ALLOW_SYNC_LISTEN = true;

    public PlayerJukeboxSettings {
        if (!Double.isFinite(ownVolume)) {
            throw new IllegalArgumentException("ownVolume must be finite: " + ownVolume);
        }
        if (!Double.isFinite(othersVolume)) {
            throw new IllegalArgumentException("othersVolume must be finite: " + othersVolume);
        }
        if (volumeRevision < 0L) {
            throw new IllegalArgumentException("volumeRevision must be >= 0: " + volumeRevision);
        }
        ownVolume = Math.max(0.0, Math.min(1.0, ownVolume));
        othersVolume = Math.max(0.0, Math.min(1.0, othersVolume));
        eq = eq == null ? PlayerEqState.initial() : eq;
    }

    /**
     * Backward-compatible constructor defaulting {@code allowSyncListen} to {@code true}.
     */
    public PlayerJukeboxSettings(
            double ownVolume,
            double othersVolume,
            long volumeRevision,
            PlayerEqState eq,
            boolean mobHeadbangEnabled
    ) {
        this(ownVolume, othersVolume, volumeRevision, eq, mobHeadbangEnabled, DEFAULT_ALLOW_SYNC_LISTEN);
    }

    public PlayerJukeboxSettings withAllowSyncListen(boolean allow) {
        return new PlayerJukeboxSettings(ownVolume, othersVolume, volumeRevision, eq, mobHeadbangEnabled, allow);
    }

    public static PlayerJukeboxSettings defaults() {
        return new PlayerJukeboxSettings(
                DEFAULT_OWN_VOLUME,
                DEFAULT_OTHERS_VOLUME,
                0L,
                PlayerEqState.initial(),
                true,
                DEFAULT_ALLOW_SYNC_LISTEN
        );
    }
}
