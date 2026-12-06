package dev.fugu.jukebox.core.policy;

/**
 * Pure-Java server-clock offset EMA estimator and playback drift resync controller.
 *
 * <p>Triggers a resync seek whenever {@code |localPositionMs - expectedPositionMs| > driftThresholdMs}
 * (default 300ms), subject to a {@code resyncCooldownMs} debounce (default 1500ms) to avoid
 * repeated audible seek stutter.
 */
public final class SyncDriftController {
    public static final long DEFAULT_DRIFT_THRESHOLD_MS = 300L;
    public static final long DEFAULT_RESYNC_COOLDOWN_MS = 1500L;
    public static final double DEFAULT_CLOCK_ALPHA = 0.2;

    public record DriftDecision(
            boolean shouldSeek,
            long targetPositionMs,
            long driftMs,
            long estimatedServerNowMs
    ) {
    }

    private final long driftThresholdMs;
    private final long resyncCooldownMs;
    private final double clockAlpha;

    private boolean offsetInitialized;
    private double clockOffsetMs;
    private boolean hasResynced;
    private long lastResyncClientMs;

    public SyncDriftController() {
        this(DEFAULT_DRIFT_THRESHOLD_MS, DEFAULT_RESYNC_COOLDOWN_MS, DEFAULT_CLOCK_ALPHA);
    }

    public SyncDriftController(long driftThresholdMs, long resyncCooldownMs, double clockAlpha) {
        if (driftThresholdMs < 0L) {
            throw new IllegalArgumentException("driftThresholdMs must be >= 0");
        }
        if (resyncCooldownMs < 0L) {
            throw new IllegalArgumentException("resyncCooldownMs must be >= 0");
        }
        if (!Double.isFinite(clockAlpha) || clockAlpha <= 0.0 || clockAlpha > 1.0) {
            throw new IllegalArgumentException("clockAlpha must be in (0, 1]");
        }
        this.driftThresholdMs = driftThresholdMs;
        this.resyncCooldownMs = resyncCooldownMs;
        this.clockAlpha = clockAlpha;
    }

    public void reset() {
        this.offsetInitialized = false;
        this.clockOffsetMs = 0.0;
        this.hasResynced = false;
        this.lastResyncClientMs = 0L;
    }

    public void recordInitialSeek(long clientNowMs) {
        this.hasResynced = true;
        this.lastResyncClientMs = clientNowMs;
    }

    public void observeServerClock(long serverNowMs, long clientNowMs) {
        double sampleOffset = (double) (serverNowMs - clientNowMs);
        if (!offsetInitialized) {
            this.clockOffsetMs = sampleOffset;
            this.offsetInitialized = true;
        } else {
            this.clockOffsetMs = (clockAlpha * sampleOffset) + ((1.0 - clockAlpha) * this.clockOffsetMs);
        }
    }

    public boolean isOffsetInitialized() {
        return offsetInitialized;
    }

    public double clockOffsetMs() {
        return clockOffsetMs;
    }

    public long estimateServerNowMs(long clientNowMs) {
        if (!offsetInitialized) {
            return clientNowMs;
        }
        return clientNowMs + Math.round(clockOffsetMs);
    }

    public DriftDecision evaluate(
            long serverNowMs,
            long serverPositionMs,
            boolean serverPaused,
            long localPositionMs,
            long clientNowMs
    ) {
        observeServerClock(serverNowMs, clientNowMs);
        long estimatedServerNow = estimateServerNowMs(clientNowMs);
        long expectedPositionMs;
        if (serverPaused) {
            expectedPositionMs = Math.max(0L, serverPositionMs);
        } else {
            long elapsedSinceStamp = Math.max(0L, estimatedServerNow - serverNowMs);
            expectedPositionMs = Math.max(0L, serverPositionMs + elapsedSinceStamp);
        }
        long driftMs = localPositionMs - expectedPositionMs;
        if (Math.abs(driftMs) <= driftThresholdMs) {
            return new DriftDecision(false, expectedPositionMs, driftMs, estimatedServerNow);
        }
        if (hasResynced && (clientNowMs - lastResyncClientMs) < resyncCooldownMs) {
            return new DriftDecision(false, expectedPositionMs, driftMs, estimatedServerNow);
        }
        hasResynced = true;
        lastResyncClientMs = clientNowMs;
        return new DriftDecision(true, expectedPositionMs, driftMs, estimatedServerNow);
    }
}
