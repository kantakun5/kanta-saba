package dev.fugu.paper.tab;

/**
 * Read-only view of the TAB snapshot. Sources and the PlaceholderAPI expansion depend on this
 * instead of the scheduler-backed service, so they can be unit tested without a running server and
 * cannot accidentally rebuild the snapshot from an async thread.
 */
@FunctionalInterface
public interface TabSnapshotView {
    TabSnapshot snapshot();
}
