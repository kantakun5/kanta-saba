package dev.fugu.tv.core.protocol;

/**
 * Asks the server for a fresh state anchor ({@code kind = "sync_query"},
 * remote and nearby alike write nothing to the playback ledger). Protocol
 * version 2 adds {@code expectedSubscriptionGeneration >= 1}, the client's
 * last-applied timeline/state/queue revisions and {@code resyncRequired}.
 * An empty {@code tvId} means the currently subscribed TV.
 */
public record TvSyncQueryAction(
        String tvId,
        String requestId,
        long expectedSubscriptionGeneration,
        long lastAppliedTimelineGeneration,
        long lastAppliedStateRevision,
        long lastAppliedQueueRevision,
        boolean resyncRequired) implements TvClientAction {

    public TvSyncQueryAction {
        tvId = tvId == null ? "" : tvId;
        TvStateAnchorFrame.requireUtf8Within(tvId, "tvId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
        if (expectedSubscriptionGeneration < 1) {
            throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
        }
        if (lastAppliedTimelineGeneration < 0 || lastAppliedStateRevision < 0 || lastAppliedQueueRevision < 0) {
            throw new IllegalArgumentException("last-applied generations/revisions must not be negative");
        }
    }
}
