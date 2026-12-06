package dev.fugu.jukebox.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Immutable user album (ordered list of track IDs).
 */
public record Album(
        String albumId,
        String name,
        List<String> trackIds,
        String coverHash,
        long createdAtEpochSec,
        long updatedAtEpochSec
) {
    public Album {
        Objects.requireNonNull(albumId, "albumId");
        if (albumId.isBlank()) {
            throw new IllegalArgumentException("albumId must not be blank");
        }
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        trackIds = trackIds == null ? List.of() : List.copyOf(trackIds);
        coverHash = coverHash == null ? "" : coverHash;
    }
}
