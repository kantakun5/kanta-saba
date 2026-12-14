package dev.fugu.villager;

import dev.fugu.api.map.MapEventProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/** Exposes cached fixed-trader locations to {@code fugu-map} as {@link MapEventCategory#LANDMARK_ADMIN}. */
public final class TraderMapEventProvider implements MapEventProvider {
    public static final String PROVIDER_ID = "fugu-villager-traders";

    private final TraderLocationStore store;
    private final Function<String, Optional<TraderDefinition>> catalogLookup;

    public TraderMapEventProvider(TraderLocationStore store, TraderCatalog catalog) {
        this(store, catalog == null ? id -> Optional.empty() : catalog::get);
    }

    public TraderMapEventProvider(
            TraderLocationStore store,
            Function<String, Optional<TraderDefinition>> catalogLookup) {
        this.store = Objects.requireNonNull(store, "store");
        this.catalogLookup = Objects.requireNonNull(catalogLookup, "catalogLookup");
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public MapEventCategory category() {
        return MapEventCategory.LANDMARK_ADMIN;
    }

    @Override
    public List<MapEventMarker> snapshotEvents(long nowMs) {
        List<TraderLocationStore.TraderLocation> locs = store.all();
        if (locs.isEmpty()) {
            return List.of();
        }
        List<MapEventMarker> markers = new ArrayList<>(locs.size());
        for (TraderLocationStore.TraderLocation loc : locs) {
            if (loc == null
                    || loc.traderId().isBlank()
                    || loc.worldName().isBlank()
                    || !Double.isFinite(loc.x())
                    || !Double.isFinite(loc.y())
                    || !Double.isFinite(loc.z())) {
                continue;
            }
            TraderDefinition def = safeLookup(loc.traderId());
            String title;
            String description;
            if (def != null) {
                String displayName = def.displayName();
                title = (displayName == null || displayName.isBlank()) ? loc.traderId() : displayName.trim();
                description = buildDescription(def);
            } else {
                title = loc.traderId();
                description = "常設商人 (" + loc.traderId() + ")";
            }
            markers.add(
                    new MapEventMarker(
                            "trader:" + loc.traderId(),
                            MapEventCategory.LANDMARK_ADMIN,
                            title,
                            description,
                            loc.worldName(),
                            loc.x(),
                            loc.y(),
                            loc.z(),
                            0.0,
                            0L,
                            0L,
                            true));
        }
        return List.copyOf(markers);
    }

    private TraderDefinition safeLookup(String traderId) {
        try {
            Optional<TraderDefinition> opt = catalogLookup.apply(traderId);
            return opt == null ? null : opt.orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String buildDescription(TraderDefinition def) {
        String genre = def.genre() == null ? "" : def.genre().trim();
        if (genre.isEmpty()) {
            return "常設商人";
        }
        StringBuilder sb = new StringBuilder(genre).append("（取引");
        if (def.buybackAll() || !def.buyback().isEmpty()) {
            sb.append("・買取");
        }
        if (!def.deliveries().isEmpty()) {
            sb.append("・納品");
        }
        sb.append("）");
        return sb.toString();
    }
}
