package dev.fugu.api.actionbar;

/**
 * Result of a single publish attempt by an {@link ActionBarPublisher} (B-272).
 *
 * <p>{@link #ACCEPTED} means the send call completed normally; it is not a guarantee that the
 * client rendered the text. {@link #NOT_SENT} means the text definitely was not sent (for
 * example the player is offline or the session generation changed before sending).
 * {@link #UNKNOWN} means the outcome could not be confirmed (for example the send call threw),
 * so callers must not assume the previous display state.
 */
public enum ActionBarPublishResult {
    ACCEPTED,
    NOT_SENT,
    UNKNOWN
}
