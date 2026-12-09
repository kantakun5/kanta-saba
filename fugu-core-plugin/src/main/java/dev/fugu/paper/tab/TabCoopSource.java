package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Core's co-op provider (B-215): reports {@code SAME_WORLD} only when viewer and target are
 * different online players in the same public (allow-listed NORMAL) world, while strictly
 * protecting vanish, spectator, and private worlds.
 *
 * <p>Reads only the main-thread {@link TabSnapshot}; never touches Bukkit APIs directly.
 */
public final class TabCoopSource implements TabDataSource {
    public static final String PROVIDER_ID = "core-coop";
    public static final String SAME_WORLD = "SAME_WORLD";

    private final TabSnapshotView snapshots;
    private final long ttlMs;

    public TabCoopSource(TabSnapshotView snapshots, long ttlMs) {
        this.snapshots = snapshots;
        this.ttlMs = Math.max(0L, ttlMs);
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<TabFieldKind> supportedKinds() {
        return Set.of(TabFieldKind.COOP);
    }

    @Override
    public TabDataSlice read(TabQuery query) {
        long now = System.currentTimeMillis();
        TabFieldValue value;
        try {
            TabSnapshot snapshot = snapshots.snapshot();
            if (snapshot.isStale(now, ttlMs)) {
                value = TabFieldValue.unknown(TabFieldKind.COOP, now);
            } else {
                UUID viewerId = query.viewerId();
                UUID targetId = query.targetId();
                Optional<TabSnapshot.Row> targetOpt = snapshot.row(targetId);
                if (targetOpt.isEmpty()) {
                    value = TabFieldValue.unknown(TabFieldKind.COOP, now);
                } else {
                    TabSnapshot.Row targetRow = targetOpt.orElseThrow();
                    if (targetRow.concealed()) {
                        value = TabFieldValue.hidden(TabFieldKind.COOP, now);
                    } else if (viewerId.equals(targetId)) {
                        value = TabFieldValue.unknown(TabFieldKind.COOP, now);
                    } else {
                        Optional<TabSnapshot.Row> viewerOpt = snapshot.row(viewerId);
                        String targetWorld = targetRow.publicWorldName();
                        String viewerWorld =
                                viewerOpt.map(TabSnapshot.Row::publicWorldName).orElse(null);
                        if (targetWorld != null
                                && viewerWorld != null
                                && viewerWorld.equalsIgnoreCase(targetWorld)) {
                            value = TabFieldValue.visibleText(TabFieldKind.COOP, SAME_WORLD, now);
                        } else {
                            value = TabFieldValue.unknown(TabFieldKind.COOP, now);
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            value = TabFieldValue.unavailable(TabFieldKind.COOP, now);
        }
        return new TabDataSlice(query, PROVIDER_ID, List.of(value), now);
    }
}
