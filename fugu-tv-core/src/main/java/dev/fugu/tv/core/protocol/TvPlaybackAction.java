package dev.fugu.tv.core.protocol;

/** Playback control for an already-placed TV; {@code tvId} is required. */
public record TvPlaybackAction(
        String tvId,
        String requestId,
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
        TvStateAnchorFrame.requireNonBlank(tvId, "tvId");
        TvStateAnchorFrame.requireNonBlank(requestId, "requestId");
        if (command == null) {
            throw new IllegalArgumentException("command must not be null");
        }
        if (explicitSeekSeq < 0 || targetVideoPosMs < 0) {
            throw new IllegalArgumentException("explicitSeekSeq/targetVideoPosMs must not be negative");
        }
        if (!Double.isFinite(playbackRate) || playbackRate <= 0.0d || playbackRate > 10.0d) {
            throw new IllegalArgumentException("playbackRate must be finite and in (0, 10]");
        }
    }

    public static TvPlaybackAction seek(String tvId, String requestId, long explicitSeekSeq, long targetVideoPosMs) {
        return new TvPlaybackAction(tvId, requestId, PlaybackCommand.SEEK, explicitSeekSeq, targetVideoPosMs, 1.0d);
    }
}
