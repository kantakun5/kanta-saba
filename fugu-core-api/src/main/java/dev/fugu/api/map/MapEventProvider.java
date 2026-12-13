package dev.fugu.api.map;

import java.util.List;
import java.util.Objects;

/**
 * Map event markers SPI (pure Java, no Bukkit/Paper types).
 *
 * <p>Providers aggregate fishing spots, boss raids, mob battles and admin landmarks into one
 * read-only snapshot for the map UI. Returned lists must be immutable.
 */
public interface MapEventProvider {
    enum MapEventCategory {
        FISHING,
        BOSS_RAID,
        MOB_KOMA,
        LANDMARK_ADMIN
    }

    record MapEventMarker(
            String eventId,
            MapEventCategory category,
            String title,
            String description,
            String worldName,
            double x,
            double y,
            double z,
            double radius,
            long startsAtMs,
            long expiresAtMs,
            boolean locationVisible) {
        public MapEventMarker {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(description, "description");
            Objects.requireNonNull(worldName, "worldName");
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("x/y/z must be finite");
            }
            if (!Double.isFinite(radius) || radius < 0) {
                throw new IllegalArgumentException("radius must be finite and >= 0: " + radius);
            }
            if (startsAtMs < 0) {
                throw new IllegalArgumentException("startsAtMs must be >= 0: " + startsAtMs);
            }
            if (expiresAtMs < 0) {
                throw new IllegalArgumentException("expiresAtMs must be >= 0: " + expiresAtMs);
            }
        }
    }

    String providerId();

    MapEventCategory category();

    /** Immutable snapshot of currently visible markers at {@code nowMs}. */
    List<MapEventMarker> snapshotEvents(long nowMs);
}
