package dev.fugu.tv.core.protocol;

/**
 * Playback control for an already-placed TV ({@code kind = "playback"}).
 * Protocol version 2 requires the full expected-version tuple
 * ({@code expectedSubscriptionGeneration >= 1},
 * {@code expectedTimelineGeneration >= 0}, {@code expectedStateRevision >= 0},
 * {@code expectedQueueRevision >= 0}); missing or out-of-range fields are
 * rejected at decode (no server-side completion). Carries no media selection:
 * explicit media playback is command-only.
 */
public record TvPlaybackAction(
        String tvId,
        String requestId,
        long expectedSubscriptionGeneration,
        long expectedTimelineGeneration,
        long expectedStateRevision,
        long expectedQueueRevision,
        PlaybackCommand command,
        long explicitSeekSeq,
        long targetVideoPosMs,
        double playbackRate) implements TvClientAction {

    public enum PlaybackCommand {
        PLAY,
        PAUSE,
        STOP,
        SEEK,
        SET_RATE,
        NEXT,
        PREVIOUS
    }

    public TvPlaybackAction {
        TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
        if (command == null) {
            throw new IllegalArgumentException("command must not be null");
        }
        if (expectedSubscriptionGeneration < 1) {
            throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
        }
        if (expectedTimelineGeneration < 0 || expectedStateRevision < 0 || expectedQueueRevision < 0) {
            throw new IllegalArgumentException("expected generations/revisions must not be negative");
        }
        if (explicitSeekSeq < 0 || targetVideoPosMs < 0) {
            throw new IllegalArgumentException("explicitSeekSeq/targetVideoPosMs must not be negative");
        }
        if (!Double.isFinite(playbackRate) || playbackRate <= 0.0d || playbackRate > 10.0d) {
            throw new IllegalArgumentException("playbackRate must be finite and in (0, 10]");
        }
    }

    public static TvPlaybackAction seek(String tvId, String requestId, long expectedSubscriptionGeneration,
            long expectedTimelineGeneration, long expectedStateRevision, long expectedQueueRevision,
            long explicitSeekSeq, long targetVideoPosMs) {
        return new TvPlaybackAction(tvId, requestId, expectedSubscriptionGeneration,
                expectedTimelineGeneration, expectedStateRevision, expectedQueueRevision,
                PlaybackCommand.SEEK, explicitSeekSeq, targetVideoPosMs, 1.0d);
    }
}
