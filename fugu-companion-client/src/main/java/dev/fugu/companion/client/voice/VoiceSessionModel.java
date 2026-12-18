package dev.fugu.companion.client.voice;

/**
 * Pure recording-session state machine for the voice-message UI.
 *
 * <p>Transitions:</p>
 * <ul>
 *   <li>IDLE -&gt; RECORDING via {@link #start(long)}</li>
 *   <li>RECORDING -&gt; PREVIEW via {@link #stop(long)}, or automatically when
 *       {@link #tick(long)} / {@link #autoStopped(long)} observes the 30s limit</li>
 *   <li>PREVIEW -&gt; IDLE via {@link #discard()} or {@link #cancel()}</li>
 *   <li>RECORDING -&gt; IDLE via {@link #cancel()}</li>
 * </ul>
 * <p>{@link #start(long)} during RECORDING/PREVIEW is a no-op, so a preview
 * cannot be re-recorded without discarding first. Not thread-safe; the UI
 * thread is expected to drive it.</p>
 */
public final class VoiceSessionModel {

    public enum Phase {
        IDLE,
        RECORDING,
        PREVIEW
    }

    public static final int MAX_DURATION_MS = VoiceOggEncoder.MAX_DURATION_MS;

    private Phase phase = Phase.IDLE;
    private long startMs;
    private long frozenMs;
    private boolean autoStopped;

    public Phase phase() {
        return phase;
    }

    public boolean isIdle() {
        return phase == Phase.IDLE;
    }

    public boolean isRecording() {
        return phase == Phase.RECORDING;
    }

    public boolean isPreview() {
        return phase == Phase.PREVIEW;
    }

    /** IDLE -&gt; RECORDING. No-op in RECORDING/PREVIEW. */
    public void start(long nowMs) {
        if (phase != Phase.IDLE) {
            return;
        }
        phase = Phase.RECORDING;
        startMs = nowMs;
        frozenMs = 0;
        autoStopped = false;
    }

    /** RECORDING -&gt; PREVIEW, freezing the elapsed time (capped at 30s). No-op otherwise. */
    public void stop(long nowMs) {
        if (phase != Phase.RECORDING) {
            return;
        }
        long raw = Math.max(0L, nowMs - startMs);
        if (raw >= MAX_DURATION_MS) {
            autoStopped = true;
        }
        frozenMs = Math.min(raw, MAX_DURATION_MS);
        phase = Phase.PREVIEW;
    }

    /** Any phase -&gt; IDLE, discarding the recording. */
    public void cancel() {
        phase = Phase.IDLE;
        startMs = 0;
        frozenMs = 0;
        autoStopped = false;
    }

    /** PREVIEW -&gt; IDLE. No-op in IDLE/RECORDING (use {@link #cancel()} while recording). */
    public void discard() {
        if (phase != Phase.PREVIEW) {
            return;
        }
        cancel();
    }

    /**
     * Elapsed recording time: live ({@code nowMs - start}, floored at 0,
     * not capped) while RECORDING, the frozen duration while PREVIEW,
     * and 0 while IDLE.
     */
    public long elapsedMs(long nowMs) {
        return switch (phase) {
            case IDLE -> 0L;
            case RECORDING -> Math.max(0L, nowMs - startMs);
            case PREVIEW -> frozenMs;
        };
    }

    /** Alias of {@link #elapsedMs(long)} (the frozen duration while PREVIEW). */
    public long durationMs(long nowMs) {
        return elapsedMs(nowMs);
    }

    /** {@code m:ss} label for {@link #elapsedMs(long)}. */
    public String timeLabel(long nowMs) {
        return VoiceTime.format(elapsedMs(nowMs));
    }

    /**
     * Pure query (no state change): true while a recording/preview has
     * reached {@link #MAX_DURATION_MS}. Call {@link #tick(long)} or
     * {@link #autoStopped(long)} to perform the automatic stop transition.
     */
    public boolean atLimit(long nowMs) {
        return phase != Phase.IDLE && elapsedMs(nowMs) >= MAX_DURATION_MS;
    }

    /**
     * Advances the automatic-stop check: if RECORDING and the 30s limit is
     * reached, transitions to PREVIEW (frozen at 30s) and returns true.
     */
    public boolean tick(long nowMs) {
        if (phase == Phase.RECORDING && elapsedMs(nowMs) >= MAX_DURATION_MS) {
            frozenMs = MAX_DURATION_MS;
            autoStopped = true;
            phase = Phase.PREVIEW;
            return true;
        }
        return false;
    }

    /**
     * Performs the automatic-stop check (like {@link #tick(long)}) and
     * reports whether this session was auto-stopped at the limit.
     */
    public boolean autoStopped(long nowMs) {
        tick(nowMs);
        return autoStopped && phase == Phase.PREVIEW;
    }
}
