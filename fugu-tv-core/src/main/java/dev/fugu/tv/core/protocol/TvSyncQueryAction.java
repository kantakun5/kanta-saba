package dev.fugu.tv.core.protocol;

/** Asks the server for a fresh state anchor. An empty {@code tvId} means the currently subscribed TV. */
public record TvSyncQueryAction(
        String tvId,
        String requestId,
        long lastAppliedStateRevision) implements TvClientAction {

    public TvSyncQueryAction {
        tvId = tvId == null ? "" : tvId;
        TvStateAnchorFrame.requireNonBlank(requestId, "requestId");
        if (lastAppliedStateRevision < 0) {
            throw new IllegalArgumentException("lastAppliedStateRevision must not be negative");
        }
    }
}
