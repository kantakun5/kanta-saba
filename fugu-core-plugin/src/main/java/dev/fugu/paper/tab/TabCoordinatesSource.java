package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Core's coordinate provider (B-134 §7.3). It only reads the main-thread snapshot; it never calls
 * {@code Bukkit.getPlayer}, a world, or the coordinate service from the placeholder thread.
 */
public final class TabCoordinatesSource implements TabDataSource {
    public static final String PROVIDER_ID = "core-coords";

    private final TabSnapshotView snapshots;
    private final long ttlMs;

    public TabCoordinatesSource(TabSnapshotView snapshots, long ttlMs) {
        this.snapshots = snapshots;
        this.ttlMs = Math.max(0L, ttlMs);
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<TabFieldKind> supportedKinds() {
        return Set.of(TabFieldKind.COORDINATES);
    }

    @Override
    public TabDataSlice read(TabQuery query) {
        long now = System.currentTimeMillis();
        TabFieldValue value;
        try {
            UUID target = query.targetId();
            TabSnapshot snapshot = snapshots.snapshot();
            if (snapshot.isStale(now, ttlMs)) {
                value = TabFieldValue.unknown(TabFieldKind.COORDINATES, now);
            } else {
                // Masking (spectator / vanish / world allow-list / mode) happened on the main thread.
                value = snapshot.coordinates(target, now, ttlMs);
            }
        } catch (RuntimeException ex) {
            value = TabFieldValue.unavailable(TabFieldKind.COORDINATES, now);
        }
        return new TabDataSlice(query, PROVIDER_ID, List.of(value), now);
    }
}
