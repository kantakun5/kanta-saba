package dev.fugu.enchant;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Gives falling blocks the same placed-marker semantics as the {@link PlacedBlockTracker} for
 * pistons: the source marker must follow the block to its landing position.
 *
 * <p>Paper fires two {@code EntityChangeBlockEvent}s for a falling block: first the source block
 * turning to air ({@code to=AIR}, origin still null), then the landing block ({@code to=sand},
 * origin set). Treating the first event as a failed landing deletes the placed marker before the
 * second event can move it, which made landed player-placed sand roll a Silk chest ticket
 * (B-131 S4/S5). The source event only records where the block came from.
 */
final class FallingMarkerTracker {
    private final PlacedBlockTracker markers;
    /** Falling entity UUID -> source block key, learned from the source->air event. */
    private final Map<UUID, String> sources = new HashMap<>();
    /** Falling entity UUIDs that already transferred their marker to a landing block. */
    private final Set<UUID> landed = new HashSet<>();

    FallingMarkerTracker(PlacedBlockTracker markers) {
        this.markers = markers;
    }

    /** Source block clearing: remember the origin, but keep the marker there until landing. */
    void noteSource(UUID fallingId, String sourceKey) {
        if (fallingId == null || sourceKey == null || landed.contains(fallingId)) {
            return;
        }
        sources.put(fallingId, sourceKey);
    }

    /**
     * Landing block placement: move the source marker to the landing block exactly once. A
     * natural falling block has no source marker, so this never mints one.
     */
    void land(UUID fallingId, String originKey, String landingKey) {
        if (fallingId == null) {
            return;
        }
        String source = originKey != null ? originKey : sources.get(fallingId);
        if (source != null && landingKey != null) {
            markers.transfer(source, landingKey);
        }
        landed.add(fallingId);
        sources.remove(fallingId);
    }

    /**
     * Entity removal: a landed block already owns the marker at its new position, so removing the
     * origin here must be skipped. A block that dies without landing (void, explosion, /kill)
     * removes its source marker so it cannot shadow a later natural block.
     */
    void remove(UUID fallingId, String originKey) {
        if (fallingId == null) {
            return;
        }
        if (landed.remove(fallingId)) {
            return;
        }
        String source = sources.remove(fallingId);
        if (source == null) {
            source = originKey;
        }
        if (source != null) {
            markers.remove(source);
        }
    }

    int pendingSources() {
        return sources.size();
    }

    int landedCount() {
        return landed.size();
    }
}
