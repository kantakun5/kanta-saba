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
 * Core's cash provider (B-134 §7.2). The value is masked with the Core-owned opt-out before it ever
 * becomes a {@link TabFieldValue}, and the amount is only ever read for an online target from a
 * memory cache.
 *
 * <p>Cash is detail-only; it is never merged into an all-player row.
 */
public final class TabCashSource implements TabDataSource {
    public static final String PROVIDER_ID = "core-cash";

    /** Temporary R9 probe: target id and state only. Never an amount. */
    private static final java.util.logging.Logger PROBE =
            java.util.logging.Logger.getLogger("FuguCore");

    private final TabSnapshotView snapshots;
    private final TabPreferences preferences;
    private final TabCashCache cache;

    public TabCashSource(
            TabSnapshotView snapshots, TabPreferences preferences, TabCashCache cache) {
        this.snapshots = snapshots;
        this.preferences = preferences;
        this.cache = cache;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<TabFieldKind> supportedKinds() {
        return Set.of(TabFieldKind.CASH_MINOR);
    }

    @Override
    public TabDataSlice read(TabQuery query) {
        long now = System.currentTimeMillis();
        try {
            UUID target = query.targetId();
            // Never touch SQLite for an offline or unknown id: a row must not create an account.
            if (!snapshots.snapshot().online(target)) {
                probe(target, "OFFLINE", null);
                return slice(query, TabFieldValue.unknown(TabFieldKind.CASH_MINOR, now), now);
            }
            if (preferences.cashHidden(target)) {
                probe(target, "HIDDEN", null);
                return slice(query, TabFieldValue.hidden(TabFieldKind.CASH_MINOR, now), now);
            }
            TabCashCache.Read cached = cache.read(target);
            probe(target, cached.status().name(), cached.value());
            return switch (cached.status()) {
                // Not read yet: the background refresh is queued. Never a fabricated zero.
                case PENDING ->
                        slice(query, TabFieldValue.unknown(TabFieldKind.CASH_MINOR, now), now);
                // The read failed (DB timeout / writer error). It is not "not loaded" and it is
                // not zero; the value stays masked until a later retry succeeds.
                case FAILED ->
                        slice(query, TabFieldValue.unavailable(TabFieldKind.CASH_MINOR, now), now);
                case VALUE ->
                        slice(
                                query,
                                TabFieldValue.visibleNumber(
                                        TabFieldKind.CASH_MINOR,
                                        cached.value().amountMinor(),
                                        cached.value().fetchedAtEpochMs()),
                                now);
            };
        } catch (RuntimeException ex) {
            return slice(query, TabFieldValue.unavailable(TabFieldKind.CASH_MINOR, now), now);
        }
    }

    private static TabDataSlice slice(TabQuery query, TabFieldValue value, long now) {
        return new TabDataSlice(query, PROVIDER_ID, List.of(value), now);
    }

    /** Temporary R9 probe: no amounts, only the id prefix, state and fetch timestamp. */
    private static void probe(UUID target, String status, TabCashCache.Cached value) {
        try {
            String id = target == null ? "null" : target.toString().substring(0, 8);
            PROBE.fine(
                    () ->
                            "TAB cash probe target="
                                    + id
                                    + " status="
                                    + status
                                    + " fetchedAt="
                                    + (value == null ? 0L : value.fetchedAtEpochMs()));
        } catch (RuntimeException ignored) {
            // a probe must never affect the read
        }
    }
}
