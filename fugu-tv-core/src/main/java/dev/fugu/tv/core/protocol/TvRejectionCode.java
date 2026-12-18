package dev.fugu.tv.core.protocol;

/**
 * Explicit rejection codes for {@code FTC1} actions (strictly 20 constants,
 * matching the server permission / exclusivity tables 1-to-1). Carried by name
 * in {@link TvActionResultFrame}; an unknown name on the wire is rejected.
 */
public enum TvRejectionCode {
    INVALID_FRAME,
    UNSUPPORTED_VERSION,
    FRAME_TOO_LARGE,
    STALE_SUBSCRIPTION_GENERATION,
    STALE_TIMELINE_GENERATION,
    STALE_STATE_REVISION,
    STALE_QUEUE_REVISION,
    REMOTE_WATCH_ALONG_READ_ONLY,
    PERMISSION_DENIED,
    OUT_OF_RANGE,
    TV_NOT_ACTIVE,
    UNSUPPORTED_COMMAND,
    UNAPPROVED_LOCAL_MEDIA,
    INVALID_PLAYBACK_STATE,
    QUEUE_EMPTY_OR_BOUNDARY,
    ACTOR_SESSION_INVALIDATED,
    RESYNC_RESUBSCRIBE_REQUIRED,
    SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED,
    PURCHASE_WIRE_DISABLED_IN_WAVE2A,
    RATE_LIMITED
}
