package dev.fugu.map.event;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.db.MapDatabase;
import dev.fugu.map.pin.MapPinService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

/**
 * Aggregates {@link MapEventProvider} markers (fishing / boss-raid / mob-koma systems)
 * together with persisted admin events (B-242b section 2.2).
 *
 * <p>Every emitted marker passes through the mapped-world allowlist: markers that are not
 * location-visible (restricted worlds, or hidden by their provider) are converted to
 * banners with all location fields zeroed ({@code worldName=""}, {@code x=y=z=0},
 * {@code radius=0}, {@code locationVisible=false}) so restricted worlds (raid/hunt arenas)
 * can never leak raw coordinates. Admin events are persisted with the category given at
 * creation time.
 */
public final class MapEventAggregator {
    private static final int MAX_TITLE_CODE_POINTS = 64;
    private static final int MAX_DESCRIPTION_CODE_POINTS = 256;

    private final MapDatabase database;
    private final Supplier<FuguMapConfig> configSupplier;
    private final ConcurrentMap<String, MapEventProvider> providers = new ConcurrentHashMap<>();

    public MapEventAggregator(MapDatabase database, FuguMapConfig config) {
        this(database, () -> {
            Objects.requireNonNull(config, "config");
            return config;
        });
    }

    public MapEventAggregator(MapDatabase database, Supplier<FuguMapConfig> configSupplier) {
        this.database = Objects.requireNonNull(database, "database");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
    }

    public void registerProvider(MapEventProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.put(Objects.requireNonNull(provider.providerId(), "providerId"), provider);
    }

    public void unregisterProvider(String providerId) {
        if (providerId != null) {
            providers.remove(providerId);
        }
    }

    /**
     * Snapshot of all provider markers plus active admin events at {@code nowMs}, with the
     * mapped-world filter applied to every output. A misbehaving provider is skipped, and a
     * single corrupt persisted row is isolated per-row, rather than failing the whole snapshot.
     */
    public List<MapEventProvider.MapEventMarker> snapshotAll(long nowMs) {
        List<MapEventProvider.MapEventMarker> out = new ArrayList<>();
        for (MapEventProvider provider : providers.values()) {
            List<MapEventProvider.MapEventMarker> markers;
            try {
                markers = provider.snapshotEvents(nowMs);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (markers == null) {
                continue;
            }
            for (MapEventProvider.MapEventMarker marker : markers) {
                if (marker != null) {
                    out.add(applyWorldFilter(marker));
                }
            }
        }
        for (MapDatabase.AdminEventRow row : database.loadActiveAdminEvents(nowMs)) {
            try {
                out.add(applyWorldFilter(new MapEventProvider.MapEventMarker(
                        row.eventId(),
                        parseCategory(row.category()),
                        row.title(),
                        row.description(),
                        row.world(),
                        row.x(),
                        row.y(),
                        row.z(),
                        row.radius(),
                        row.startsAtMs(),
                        row.expiresAtMs(),
                        true)));
            } catch (RuntimeException corruptRow) {
                // Isolate a single corrupt persisted row (e.g. negative radius) so one bad
                // row can never take down the whole event aggregation.
                continue;
            }
        }
        out.sort(Comparator.comparingLong(MapEventProvider.MapEventMarker::startsAtMs)
                .thenComparing(MapEventProvider.MapEventMarker::eventId));
        return List.copyOf(out);
    }

    /**
     * Creates and persists an admin event pin; returns the stored row.
     *
     * @throws IllegalArgumentException when coordinates/radius are non-finite, radius or
     *                                  timestamps are negative, or the sanitized title is empty
     */
    public MapDatabase.AdminEventRow createAdminEvent(
            String title,
            String description,
            MapEventProvider.MapEventCategory category,
            String world,
            double x,
            double y,
            double z,
            double radius,
            long startsAtMs,
            long expiresAtMs,
            String createdBy) {
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(createdBy, "createdBy");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("x/y/z must be finite");
        }
        if (!Double.isFinite(radius) || radius < 0) {
            throw new IllegalArgumentException("radius must be finite and >= 0: " + radius);
        }
        if (startsAtMs < 0 || expiresAtMs < 0) {
            throw new IllegalArgumentException(
                    "startsAtMs/expiresAtMs must be >= 0: " + startsAtMs + "/" + expiresAtMs);
        }
        String cleanTitle = MapPinService.sanitize(title, MAX_TITLE_CODE_POINTS);
        if (cleanTitle.isEmpty()) {
            throw new IllegalArgumentException("title must not be empty after sanitization");
        }
        String cleanDescription = MapPinService.sanitize(description, MAX_DESCRIPTION_CODE_POINTS);
        var row = new MapDatabase.AdminEventRow(
                UUID.randomUUID().toString(),
                cleanTitle,
                cleanDescription,
                category.name(),
                world,
                x,
                y,
                z,
                radius,
                startsAtMs,
                expiresAtMs,
                createdBy);
        database.upsertAdminEvent(row);
        return row;
    }

    public boolean removeAdminEvent(String eventId) {
        if (eventId == null) {
            return false;
        }
        return database.deleteAdminEvent(eventId);
    }

    private MapEventProvider.MapEventMarker applyWorldFilter(MapEventProvider.MapEventMarker marker) {
        boolean visible = marker.locationVisible() && configSupplier.get().isMappedWorld(marker.worldName());
        if (visible) {
            return marker;
        }
        // Banner conversion: never leak a restricted world's name or raw coordinates.
        return new MapEventProvider.MapEventMarker(
                marker.eventId(),
                marker.category(),
                marker.title(),
                marker.description(),
                "",
                0.0,
                0.0,
                0.0,
                0.0,
                marker.startsAtMs(),
                marker.expiresAtMs(),
                false);
    }

    private static MapEventProvider.MapEventCategory parseCategory(String category) {
        try {
            return MapEventProvider.MapEventCategory.valueOf(category);
        } catch (RuntimeException e) {
            return MapEventProvider.MapEventCategory.LANDMARK_ADMIN;
        }
    }
}
