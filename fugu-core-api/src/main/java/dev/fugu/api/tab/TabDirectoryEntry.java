package dev.fugu.api.tab;

import java.util.Objects;
import java.util.UUID;

/**
 * One row of the Core player directory. It is built from login/quit events, not from playerdata.
 *
 * <p>{@code lastSeenEpochMs} is required and must be positive, so offline search is always
 * age-aware. {@code firstSeenEpochMs} is 0 when the index does not know it.
 */
public record TabDirectoryEntry(
        UUID playerId, String currentName, long firstSeenEpochMs, long lastSeenEpochMs) {

    public TabDirectoryEntry {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(currentName, "currentName");
        if (currentName.isBlank()) {
            throw new IllegalArgumentException("currentName must not be blank");
        }
        if (firstSeenEpochMs < 0 || lastSeenEpochMs <= 0) {
            throw new IllegalArgumentException("firstSeen must be >= 0 and lastSeen must be > 0");
        }
        if (firstSeenEpochMs > lastSeenEpochMs) {
            throw new IllegalArgumentException("firstSeen must not be after lastSeen");
        }
    }
}
