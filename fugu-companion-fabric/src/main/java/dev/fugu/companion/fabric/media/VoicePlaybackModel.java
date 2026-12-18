package dev.fugu.companion.fabric.media;

import java.util.Locale;

/**
 * Pure playback state for local voice playback (B-261): at most one clip
 * (remote {@code fugu:voice_offer} or local preview) plays at a time; a new
 * {@code begin*} replaces the previous one. Also owns the client-local stop
 * command syntax so the chat click interceptor and tests agree on it.
 */
public final class VoicePlaybackModel {
    public enum Phase {
        IDLE,
        LOADING,
        PLAYING
    }

    public enum Kind {
        REMOTE,
        PREVIEW
    }

    /** Client-local stop command shown in chat; intercepted, never sent to the server. */
    public static final String STOP_COMMAND = "fugu voice stop";

    private Phase phase = Phase.IDLE;
    private Kind kind = Kind.REMOTE;
    private String assetId = "";
    private int durationMs;

    public Phase phase() {
        return phase;
    }

    public Kind kind() {
        return kind;
    }

    public String assetId() {
        return assetId;
    }

    public int durationMs() {
        return durationMs;
    }

    public boolean isIdle() {
        return phase == Phase.IDLE;
    }

    public boolean isLoading() {
        return phase == Phase.LOADING;
    }

    public boolean isPlaying() {
        return phase == Phase.PLAYING;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    /** A new fetch/preview decode supersedes any current playback. */
    public void beginLoading(Kind kind, String assetId, int durationMs) {
        this.kind = kind == null ? Kind.REMOTE : kind;
        this.assetId = assetId == null ? "" : assetId;
        this.durationMs = Math.max(0, durationMs);
        this.phase = Phase.LOADING;
    }

    public void beginPlaying(Kind kind, String assetId, int durationMs) {
        this.kind = kind == null ? Kind.REMOTE : kind;
        this.assetId = assetId == null ? "" : assetId;
        this.durationMs = Math.max(0, durationMs);
        this.phase = Phase.PLAYING;
    }

    public void finish() {
        phase = Phase.IDLE;
        assetId = "";
        durationMs = 0;
    }

    /** Alias of {@link #finish()} for the user-stop path. */
    public void stop() {
        finish();
    }

    /** True for {@code fugu voice stop} (optional leading slash, case-insensitive, flexible spacing). */
    public static boolean isStopCommand(String command) {
        if (command == null) {
            return false;
        }
        String trimmed = command.trim();
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1).trim();
        }
        String[] parts = trimmed.toLowerCase(Locale.ROOT).split("\\s+");
        return parts.length == 3
                && parts[0].equals("fugu")
                && parts[1].equals("voice")
                && parts[2].equals("stop");
    }
}
