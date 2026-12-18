package dev.fugu.api.tab;

import java.util.Set;

/**
 * Read-only TAB field provider that a module registers with
 * {@code Bukkit.getServicesManager().register}.
 *
 * <p>This interface deliberately has no Bukkit, database, or playerdata dependency.
 * Implementations may read their own service on the main thread, but {@link #read} itself must be
 * cheap and must not call {@code Bukkit.getPlayer}, inventories, or blocking I/O.
 *
 * <p>Rules:
 *
 * <ul>
 *   <li>Answer only for {@link TabQuery#targetId()}. Never substitute the viewer.
 *   <li>Return a slice whose {@link TabDataSlice#query()} equals the request.
 *   <li>Do not throw. Use {@link TabFieldValue#unavailable} for a failed lookup and
 *       {@link TabFieldValue#unknown} for "not yet".
 *   <li>Use {@link TabFieldValue#hidden} for an opt-out. Do not put the real value anywhere in the
 *       slice.
 * </ul>
 */
public interface TabDataSource {
    /** Stable short id, used for diagnostics only. */
    String providerId();

    /** Kinds this provider may return. May be empty for a coordinator. */
    Set<TabFieldKind> supportedKinds();

    /** Returns one immutable slice for the requested target. */
    TabDataSlice read(TabQuery query);
}
