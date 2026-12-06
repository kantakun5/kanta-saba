package dev.fugu.jukebox.core.model;

import java.util.Objects;

/**
 * Immutable track metadata.
 */
public record TrackMeta(
        String trackId,
        String audioHash,
        String coverHash,
        String title,
        String artist,
        long durationMs,
        String sourceKey,
        String format,
        String coverSource,
        long addedAtEpochSec
) {
    public TrackMeta {
        Objects.requireNonNull(trackId, "trackId");
        if (trackId.isBlank()) {
            throw new IllegalArgumentException("trackId must not be blank");
        }
        Objects.requireNonNull(audioHash, "audioHash");
        coverHash = coverHash == null ? "" : coverHash;
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
        durationMs = Math.max(0L, durationMs);
        sourceKey = sourceKey == null ? "" : sourceKey;
        format = (format == null || format.isBlank()) ? "opus" : format;
        coverSource = coverSource == null ? "" : coverSource;
    }
}
