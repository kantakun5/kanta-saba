package dev.fugu.tv.core.sync;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvClockPongFrame;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Client-side playback synchronization clock.
 *
 * <p>Packets alone never rebind the clock: stale connection/TV/subscription/timeline
 * packets are discarded without touching current state. Only an explicit confirmed
 * lifecycle transition ({@link #onConfirmedSessionLifecycle}) rebinds and waits for
 * a fresh initial snapshot. Corrections only apply to stable seekable playback;
 * paused/stopped/buffering/error states and live/non-seekable playback never get
 * rate correction (paused may hard-seek to a still position on large drift).</p>
 */
public final class TvSyncClock {
    public static final long HOLD_THRESHOLD_MS = 250L;
    public static final long SOFT_THRESHOLD_MS = 1_200L;
    public static final long HARD_SEEK_COOLDOWN_MS = 1_500L;
    public static final long MAX_RTT_MS = 5_000L;
    public static final long MONO_JUMP_THRESHOLD_MS = 30_000L;
    private static final double OFFSET_EMA_ALPHA = 0.2d;

    public enum Mode {
        IGNORE_STALE_CONTEXT,
        IGNORE_STALE_REVISION,
        IDEMPOTENT_NOOP,
        CONFLICT_RESYNC_REQUIRED,
        HOLD,
        SOFT_ADJUST,
        HARD_SEEK,
        STOPPED_OR_HOLD,
        LIVE_PASSTHROUGH
    }

    /** {@code targetPositionMs} is -1 when no seek target is requested. */
    public record Result(Mode mode, double playbackRate, long targetPositionMs, long driftMs) {
        public Result {
            Objects.requireNonNull(mode, "mode");
            if (!Double.isFinite(playbackRate)) {
                throw new IllegalArgumentException("playbackRate must be finite");
            }
        }

        public boolean seekRequired() {
            return mode == Mode.HARD_SEEK;
        }
    }

    private record PendingPing(long subscriptionGeneration, long clientSendMonoMs, long localDeadlineMonoMs) {
    }

    private final LongSupplier monotonicClockMs;
    private final Map<String, PendingPing> pendingPings = new HashMap<>();

    private boolean bound;
    private String activeConnectionId;
    private String activeTvId;
    private long activeSubscriptionGeneration;
    private long activeTimelineGeneration;
    private boolean hasAppliedInitialSnapshot;
    private long lastAppliedStateRevision = -1L;
    private String lastAppliedContentFingerprint;
    private long lastExplicitSeekSeq = -1L;
    private long lastQueueRevision = -1L;

    private boolean hasOffsetEstimate;
    private double estimatedServerMinusMonoMs;
    private boolean hasLastMonoObservation;
    private long lastMonoObservationMs;
    private boolean hasLastHardSeek;
    private long lastHardSeekMonoMs;

    public TvSyncClock(LongSupplier monotonicClockMs) {
        this.monotonicClockMs = Objects.requireNonNull(monotonicClockMs, "monotonicClockMs");
    }

    public void onConfirmedSessionLifecycle(String connectionId, String tvId, long subscriptionGeneration,
            long timelineGeneration) {
        if (connectionId == null || connectionId.isBlank()) {
            throw new IllegalArgumentException("connectionId must not be blank");
        }
        if (tvId == null || tvId.isBlank()) {
            throw new IllegalArgumentException("tvId must not be blank");
        }
        if (subscriptionGeneration < 0 || timelineGeneration < 0) {
            throw new IllegalArgumentException("generations must not be negative");
        }
        bound = true;
        activeConnectionId = connectionId;
        activeTvId = tvId;
        activeSubscriptionGeneration = subscriptionGeneration;
        activeTimelineGeneration = timelineGeneration;
        resetSyncState(false);
        long now = monotonicClockMs.getAsLong();
        hasLastMonoObservation = true;
        lastMonoObservationMs = now;
    }

    public void onConfirmedDisconnect() {
        bound = false;
        activeConnectionId = null;
        activeTvId = null;
        activeSubscriptionGeneration = 0L;
        activeTimelineGeneration = 0L;
        resetSyncState(true);
    }

    private void resetSyncState(boolean clearMonoObservation) {
        hasAppliedInitialSnapshot = false;
        lastAppliedStateRevision = -1L;
        lastAppliedContentFingerprint = null;
        lastExplicitSeekSeq = -1L;
        lastQueueRevision = -1L;
        pendingPings.clear();
        hasOffsetEstimate = false;
        estimatedServerMinusMonoMs = 0.0d;
        hasLastHardSeek = false;
        lastHardSeekMonoMs = 0L;
        if (clearMonoObservation) {
            hasLastMonoObservation = false;
        }
    }

    public void registerPing(String pingId, long localTtlMs) {
        if (pingId == null || pingId.isBlank()) {
            throw new IllegalArgumentException("pingId must not be blank");
        }
        if (localTtlMs <= 0L) {
            throw new IllegalArgumentException("localTtlMs must be positive");
        }
        if (!bound) {
            throw new IllegalStateException("No confirmed session is bound");
        }
        long now = monotonicClockMs.getAsLong();
        if (isMonoRetreat(now)) {
            resetOffsetEstimate();
            pendingPings.clear();
        }
        long deadline = now > Long.MAX_VALUE - localTtlMs ? Long.MAX_VALUE : now + localTtlMs;
        pendingPings.put(pingId, new PendingPing(activeSubscriptionGeneration, now, deadline));
        hasLastMonoObservation = true;
        lastMonoObservationMs = now;
    }

    /**
     * Consumes a pong sample. Returns true only when the ping id, subscription
     * generation, client send time, local deadline, mono-clock sanity and the
     * {@code 0..5000ms} RTT bound all pass and the offset estimate was updated.
     */
    public boolean observePong(TvClockPongFrame pong) {
        if (pong == null || !bound) {
            return false;
        }
        // Do not remove yet: a tampered pong (wrong generation / wrong send time)
        // must not destroy the legitimate pending ping.
        PendingPing pending = pendingPings.get(pong.pingId());
        if (pending == null) {
            return false;
        }
        if (pong.subscriptionGeneration() != pending.subscriptionGeneration()
                || pong.subscriptionGeneration() != activeSubscriptionGeneration) {
            return false;
        }
        if (pong.clientSendMonoMs() != pending.clientSendMonoMs()) {
            return false;
        }
        long now = monotonicClockMs.getAsLong();
        if (now < pending.clientSendMonoMs() || isMonoRetreat(now)) {
            resetOffsetEstimate();
            pendingPings.clear();
            hasLastMonoObservation = true;
            lastMonoObservationMs = now;
            return false;
        }
        if (now - pending.clientSendMonoMs() > MONO_JUMP_THRESHOLD_MS) {
            // Forward jump while a pong was outstanding: contradicting evidence.
            resetOffsetEstimate();
            pendingPings.clear();
            hasLastMonoObservation = true;
            lastMonoObservationMs = now;
            return false;
        }
        if (now > pending.localDeadlineMonoMs()) {
            pendingPings.remove(pong.pingId());
            return false;
        }
        long rttMs = now - pending.clientSendMonoMs();
        if (rttMs < 0L || rttMs > MAX_RTT_MS) {
            pendingPings.remove(pong.pingId());
            return false;
        }
        double midpointMono = pending.clientSendMonoMs() + (rttMs / 2.0d);
        double sampleOffset = (double) pong.serverEpochMs() - midpointMono;
        if (hasOffsetEstimate && Math.abs(sampleOffset - estimatedServerMinusMonoMs) > MONO_JUMP_THRESHOLD_MS) {
            resetOffsetEstimate();
            pendingPings.clear();
            hasLastMonoObservation = true;
            lastMonoObservationMs = now;
            return false;
        }
        pendingPings.remove(pong.pingId());
        if (!hasOffsetEstimate) {
            estimatedServerMinusMonoMs = sampleOffset;
            hasOffsetEstimate = true;
        } else {
            estimatedServerMinusMonoMs = estimatedServerMinusMonoMs
                    + OFFSET_EMA_ALPHA * (sampleOffset - estimatedServerMinusMonoMs);
        }
        hasLastMonoObservation = true;
        lastMonoObservationMs = now;
        return true;
    }

    /** Alias with result-style naming. */
    public boolean observePongResult(TvClockPongFrame pong) {
        return observePong(pong);
    }

    public Result evaluate(TvStateAnchorFrame anchor, long actualLocalPosMs) {
        Objects.requireNonNull(anchor, "anchor");
        if (!bound || !anchor.connectionId().equals(activeConnectionId)
                || !anchor.tvId().equals(activeTvId)
                || anchor.subscriptionGeneration() != activeSubscriptionGeneration
                || anchor.timelineGeneration() < activeTimelineGeneration) {
            return new Result(Mode.IGNORE_STALE_CONTEXT, 1.0d, -1L, 0L);
        }

        String fingerprint = contentFingerprint(anchor);
        long previousTimeline = activeTimelineGeneration;
        if (hasAppliedInitialSnapshot && anchor.timelineGeneration() == activeTimelineGeneration) {
            if (anchor.stateRevision() < lastAppliedStateRevision) {
                return new Result(Mode.IGNORE_STALE_REVISION, 1.0d, -1L, 0L);
            }
            if (anchor.stateRevision() == lastAppliedStateRevision) {
                if (fingerprint.equals(lastAppliedContentFingerprint)) {
                    return new Result(Mode.IDEMPOTENT_NOOP, 1.0d, -1L, 0L);
                }
                return new Result(Mode.CONFLICT_RESYNC_REQUIRED, 1.0d, -1L, 0L);
            }
        }
        if (hasAppliedInitialSnapshot && anchor.timelineGeneration() > activeTimelineGeneration
                && anchor.stateRevision() <= lastAppliedStateRevision) {
            return new Result(Mode.IGNORE_STALE_REVISION, 1.0d, -1L, 0L);
        }

        long nowMono = monotonicClockMs.getAsLong();
        if (isMonoRetreat(nowMono)) {
            resetOffsetEstimate();
            pendingPings.clear();
        }
        // A long gap between evaluate/registerPing calls is ordinary playback
        // time passing; it must never reset the offset estimate by itself.
        boolean initialSnapshot = !hasAppliedInitialSnapshot;
        // On the initial snapshot the seek sequence only establishes the baseline;
        // the drift bands below decide the first correction.
        boolean explicitSeekUpdated = !initialSnapshot && anchor.explicitSeekSeq() > lastExplicitSeekSeq;
        boolean timelineProgressed = anchor.timelineGeneration() > previousTimeline;

        // Accept this anchor.
        hasAppliedInitialSnapshot = true;
        lastAppliedStateRevision = anchor.stateRevision();
        lastAppliedContentFingerprint = fingerprint;
        lastQueueRevision = anchor.queueRevision();
        if (anchor.timelineGeneration() > activeTimelineGeneration) {
            activeTimelineGeneration = anchor.timelineGeneration();
        }
        if (anchor.explicitSeekSeq() > lastExplicitSeekSeq) {
            lastExplicitSeekSeq = anchor.explicitSeekSeq();
        }
        hasLastMonoObservation = true;
        lastMonoObservationMs = nowMono;

        long expectedPosMs = expectedPositionMs(anchor, nowMono);
        long driftMs = expectedPosMs - actualLocalPosMs;
        TvSharedMediaView media = anchor.currentMedia();
        boolean seekable = media != null
                && media.seekability() == TvMediaReference.Seekability.SEEKABLE
                && !isLive(media);

        return switch (anchor.playState()) {
            case IDLE, ERROR, BUFFERING -> new Result(Mode.STOPPED_OR_HOLD, 0.0d, -1L, driftMs);
            case PAUSED -> {
                if (seekable && Math.abs(driftMs) > SOFT_THRESHOLD_MS) {
                    markHardSeek(nowMono);
                    yield new Result(Mode.HARD_SEEK, 0.0d, expectedPosMs, driftMs);
                }
                yield new Result(Mode.HOLD, 0.0d, -1L, driftMs);
            }
            case PLAYING -> {
                if (!seekable) {
                    yield new Result(Mode.LIVE_PASSTHROUGH, 1.0d, -1L, driftMs);
                }
                if (explicitSeekUpdated || timelineProgressed) {
                    markHardSeek(nowMono);
                    yield new Result(Mode.HARD_SEEK, 1.0d, expectedPosMs, driftMs);
                }
                long absDrift = Math.abs(driftMs);
                if (absDrift <= HOLD_THRESHOLD_MS) {
                    yield new Result(Mode.HOLD, 1.0d, -1L, driftMs);
                }
                if (absDrift <= SOFT_THRESHOLD_MS) {
                    yield new Result(Mode.SOFT_ADJUST, softRate(driftMs), -1L, driftMs);
                }
                if (!hasLastHardSeek || nowMono - lastHardSeekMonoMs >= HARD_SEEK_COOLDOWN_MS) {
                    markHardSeek(nowMono);
                    yield new Result(Mode.HARD_SEEK, 1.0d, expectedPosMs, driftMs);
                }
                yield new Result(Mode.SOFT_ADJUST, softRate(driftMs), -1L, driftMs);
            }
        };
    }

    private long expectedPositionMs(TvStateAnchorFrame anchor, long nowMono) {
        if (anchor.playState() != TvStateAnchorFrame.PlayState.PLAYING) {
            // Paused/stopped/buffering/error positions are held still: no elapsed
            // time is ever added to the anchor position.
            return anchor.anchorVideoPosMs();
        }
        if (!hasOffsetEstimate) {
            // Without a server-offset estimate the mono clock and the server epoch
            // are different time axes and must never be subtracted from each other.
            return anchor.anchorVideoPosMs();
        }
        double estimatedServerNow = (double) nowMono + estimatedServerMinusMonoMs;
        long elapsedMs = Math.round(estimatedServerNow - (double) anchor.anchorServerEpochMs());
        if (elapsedMs < 0L) {
            elapsedMs = 0L;
        }
        double rate = Math.max(anchor.playbackRate(), 0.0d);
        return anchor.anchorVideoPosMs() + Math.round(elapsedMs * rate);
    }

    private static double softRate(long driftMs) {
        return driftMs > 0L ? 1.05d : 0.95d;
    }

    private static boolean isLive(TvSharedMediaView media) {
        return media.isLiveHint() || media.seekability() == TvMediaReference.Seekability.NON_SEEKABLE_LIVE;
    }

    private void markHardSeek(long nowMono) {
        hasLastHardSeek = true;
        lastHardSeekMonoMs = nowMono;
    }

    /** True only for a backwards mono-clock move versus the last observation. */
    private boolean isMonoRetreat(long nowMono) {
        return hasLastMonoObservation && nowMono < lastMonoObservationMs;
    }

    private void resetOffsetEstimate() {
        hasOffsetEstimate = false;
        estimatedServerMinusMonoMs = 0.0d;
    }

    static String contentFingerprint(TvStateAnchorFrame anchor) {
        TvSharedMediaView media = anchor.currentMedia();
        String mediaPart = media == null ? "<null>" : String.join("|",
                media.normalizedId(), media.serviceCandidate().name(), media.title(),
                Long.toString(media.durationSec()), media.thumbnailUrlOrEmpty(),
                media.accessStatus().name(), media.seekability().name());
        return String.join("|",
                anchor.playState().name(), mediaPart,
                Long.toString(anchor.anchorVideoPosMs()),
                Long.toString(anchor.anchorServerEpochMs()),
                Double.toString(anchor.playbackRate()),
                Long.toString(anchor.explicitSeekSeq()));
    }

    // ---- inspection (deterministic tests / diagnostics) ----

    public boolean isBound() {
        return bound;
    }

    public String activeConnectionId() {
        return activeConnectionId;
    }

    public String activeTvId() {
        return activeTvId;
    }

    public long activeSubscriptionGeneration() {
        return activeSubscriptionGeneration;
    }

    public long activeTimelineGeneration() {
        return activeTimelineGeneration;
    }

    public boolean hasAppliedInitialSnapshot() {
        return hasAppliedInitialSnapshot;
    }

    public long lastAppliedStateRevision() {
        return lastAppliedStateRevision;
    }

    public long lastQueueRevision() {
        return lastQueueRevision;
    }

    public long lastExplicitSeekSeq() {
        return lastExplicitSeekSeq;
    }

    public int pendingPingCount() {
        return pendingPings.size();
    }

    public boolean hasOffsetEstimate() {
        return hasOffsetEstimate;
    }

    public double estimatedServerMinusMonoMs() {
        return estimatedServerMinusMonoMs;
    }
}
