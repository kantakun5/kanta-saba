package dev.fugu.tv.core.sync;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvClockPongFrame;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Client-side playback synchronization clock with a closed 5-state
 * subscription lifecycle (protocol version 2).
 *
 * <p>Packets alone never (re)bind the clock. The lifecycle is
 * {@code IDLE_UNSUBSCRIBED → SUBSCRIBE_PENDING → SUBSCRIBED →
 * UNSUBSCRIBE_PENDING → IDLE_UNSUBSCRIBED}, plus the terminal
 * {@code RECONNECT_REQUIRED} entered whenever confirmation is indeterminate
 * (rejection that cannot be correlated to a prior subscription, deadline
 * expiry, monotonic-clock retreat while pending, or a forced-unsubscribe
 * rejection while subscribed). Generations are never guessed: an
 * indeterminate outcome always lands in {@code RECONNECT_REQUIRED} until a
 * real disconnect ({@link #onConfirmedDisconnect()}) resets the connection.
 *
 * <p>{@link #evaluate} implements the exclusive C1-dup/C1/C2/C3/C4…C11
 * decision table in order; {@link #onActionResult} implements the
 * 5-state × {@link TvActionResultFrame} dispatch table. Connection binding
 * ({@code connectionBound}/{@code activeConnectionId}/
 * {@code lastConfirmedSubGen}) is kept separate from subscription state
 * ({@code subscribed}/{@code activeTvId}/{@code activeWatchAlong}/
 * {@code activeSubscriptionGeneration}): a confirmed unsubscribe clears the
 * latter but retains the former (and the connection-wide offset estimate)
 * so the next {@code Subscribe} must continue at {@code lastConfirmedSubGen + 1}.</p>
 *
 * <p>While a (re-)subscribe is pending, the prior subscription (if any) is
 * frozen in place: ordinary anchors are blocked by the C3 state guard, a
 * correlated rejection simply clears the pending record and restores the
 * prior lifecycle state, and only a fully correlated initial {@code FTV1}
 * (C2) replaces the subscription atomically.</p>
 */
public final class TvSyncClock {
    public static final long HOLD_THRESHOLD_MS = 250L;
    public static final long SOFT_THRESHOLD_MS = 1_200L;
    public static final long HARD_SEEK_COOLDOWN_MS = 1_500L;
    public static final long MAX_RTT_MS = 5_000L;
    public static final long MONO_JUMP_THRESHOLD_MS = 30_000L;

    /** Default pending-subscription/unsubscribe response timeout. */
    public static final long DEFAULT_LIFECYCLE_TIMEOUT_MS = 5_000L;
    public static final long MIN_LIFECYCLE_TIMEOUT_MS = 1_000L;
    public static final long MAX_LIFECYCLE_TIMEOUT_MS = 30_000L;

    private static final double OFFSET_EMA_ALPHA = 0.2d;
    private static final int MAX_SENT_OPERATION_LEDGER = 1024;

    /** Closed subscription lifecycle of the client clock. */
    public enum LifecycleState {
        IDLE_UNSUBSCRIBED,
        SUBSCRIBE_PENDING,
        SUBSCRIBED,
        UNSUBSCRIBE_PENDING,
        RECONNECT_REQUIRED
    }

    /** Outcome of {@link #evaluate}: the 12-mode exclusive decision table plus correction modes. */
    public enum Mode {
        IGNORE_STALE_CONTEXT,
        IGNORE_STALE_REVISION,
        IDEMPOTENT_NOOP,
        CONFLICT_RESYNC_REQUIRED,
        HOLD,
        SOFT_ADJUST,
        HARD_SEEK,
        STOPPED_OR_HOLD,
        LIVE_PASSTHROUGH,
        IGNORE_AWAITING_INITIAL_SNAPSHOT,
        IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE,
        QUEUE_ONLY_UPDATE
    }

    /** Disposition of one {@link TvActionResultFrame} under the 5-state dispatch table. */
    public enum ActionResultDisposition {
        /** Uncorrelated (or terminal-state) frame: discarded with zero state change. */
        IGNORED,
        /** Correlated subscribe rejection: pending cleared, prior state restored. */
        SUBSCRIBE_REJECTED_RESTORED_PRIOR,
        /** Correlated unsubscribe acceptance: {@link #onConfirmedUnsubscribe} applied. */
        UNSUBSCRIBE_CONFIRMED,
        /** Correlated operation acceptance while subscribed: subscription kept. */
        OPERATION_ACCEPTED,
        /** Correlated operation rejection (ordinary code): subscription kept. */
        OPERATION_REJECTED_STAY_SUBSCRIBED,
        /** Correlated {@code RESYNC_RESUBSCRIBE_REQUIRED}: now {@code SUBSCRIBE_PENDING}. */
        RESUBSCRIBE_REQUIRED,
        /** Indeterminate outcome: entered {@code RECONNECT_REQUIRED}. */
        RECONNECT_REQUIRED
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

    private record PendingSubscribe(String requestId, String tvId, long previousSubscriptionGeneration,
            boolean watchAlong, long deadlineMonoMs, LifecycleState priorState,
            boolean awaitingRegistration) {
        PendingSubscribe withRegistration(String newRequestId, long newDeadlineMonoMs) {
            return new PendingSubscribe(newRequestId, tvId, previousSubscriptionGeneration, watchAlong,
                    newDeadlineMonoMs, priorState, false);
        }
    }

    private record PendingUnsubscribe(String requestId, String tvId, long expectedSubscriptionGeneration,
            long deadlineMonoMs) {
    }

    private record InitialResponseKey(String connectionId, String tvId, String subscribeRequestIdOrEmpty,
            long previousSubscriptionGeneration, long subscriptionGeneration, long timelineGeneration,
            long stateRevision, long queueRevision, TvStateContentKey contentKey) {
        static InitialResponseKey of(TvStateAnchorFrame anchor, TvStateContentKey contentKey) {
            return new InitialResponseKey(anchor.connectionId(), anchor.tvId(),
                    anchor.subscribeRequestIdOrEmpty(), anchor.previousSubscriptionGeneration(),
                    anchor.subscriptionGeneration(), anchor.timelineGeneration(), anchor.stateRevision(),
                    anchor.queueRevision(), contentKey);
        }
    }

    private final LongSupplier monotonicClockMs;
    private final Map<String, PendingPing> pendingPings = new HashMap<>();
    private final Set<String> sentOperationRequestIds = new LinkedHashSet<>();

    private LifecycleState lifecycleState = LifecycleState.IDLE_UNSUBSCRIBED;
    private boolean connectionBound;
    private String activeConnectionId;
    private long lastConfirmedSubGen;

    private boolean subscribed;
    private String activeTvId;
    private boolean activeWatchAlong;
    private long activeSubscriptionGeneration;
    private long activeTimelineGeneration;
    private boolean hasAppliedInitialSnapshot;
    private long lastAppliedStateRevision = -1L;
    private TvStateContentKey lastAppliedContentKey;
    private long lastQueueRevision = -1L;
    private long lastExplicitSeekSeq = -1L;
    private InitialResponseKey lastAppliedInitialResponseKey;
    private PendingSubscribe pendingSubscribe;
    private PendingUnsubscribe pendingUnsubscribe;

    private boolean hasOffsetEstimate;
    private double estimatedServerMinusMonoMs;
    private boolean hasLastMonoObservation;
    private long lastMonoObservationMs;
    private boolean hasLastHardSeek;
    private long lastHardSeekMonoMs;

    public TvSyncClock(LongSupplier monotonicClockMs) {
        this.monotonicClockMs = Objects.requireNonNull(monotonicClockMs, "monotonicClockMs");
    }

    // ---- lifecycle registration ----

    /**
     * Records a sent {@code Subscribe}. Allowed from
     * {@code IDLE_UNSUBSCRIBED} and {@code SUBSCRIBED} (the prior subscription
     * stays frozen until a correlated initial {@code FTV1} adopts the new
     * one), and completes an awaiting-registration pending created by the
     * {@code RESYNC_RESUBSCRIBE_REQUIRED} dispatch branch. The caller-supplied
     * {@code timeoutMs} must be in {@code 1000..30000} (default
     * {@value #DEFAULT_LIFECYCLE_TIMEOUT_MS}); the deadline is
     * {@code now + timeoutMs} on the monotonic clock.
     */
    public void registerPendingSubscribe(String requestId, String tvId, long previousSubscriptionGeneration,
            boolean watchAlong, long timeoutMs) {
        long now = monotonicClockMs.getAsLong();
        pollLifecycleTimeout(now);
        TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
        if (previousSubscriptionGeneration < 0) {
            throw new IllegalArgumentException("previousSubscriptionGeneration must not be negative");
        }
        long deadline = deadlineFromTimeout(now, timeoutMs);
        if (lifecycleState == LifecycleState.SUBSCRIBE_PENDING && pendingSubscribe != null
                && pendingSubscribe.awaitingRegistration()) {
            if (!tvId.equals(pendingSubscribe.tvId())
                    || previousSubscriptionGeneration != pendingSubscribe.previousSubscriptionGeneration()
                    || watchAlong != pendingSubscribe.watchAlong()) {
                throw new IllegalArgumentException(
                        "completing registration must match the resubscribe-pending tvId/previous/watchAlong");
            }
            pendingSubscribe = pendingSubscribe.withRegistration(requestId, deadline);
            hasLastMonoObservation = true;
            lastMonoObservationMs = now;
            return;
        }
        LifecycleState prior;
        if (lifecycleState == LifecycleState.IDLE_UNSUBSCRIBED) {
            prior = LifecycleState.IDLE_UNSUBSCRIBED;
        } else if (lifecycleState == LifecycleState.SUBSCRIBED) {
            prior = LifecycleState.SUBSCRIBED;
        } else {
            throw new IllegalStateException("cannot register a subscribe from " + lifecycleState);
        }
        pendingSubscribe = new PendingSubscribe(requestId, tvId, previousSubscriptionGeneration,
                watchAlong, deadline, prior, false);
        lifecycleState = LifecycleState.SUBSCRIBE_PENDING;
        hasLastMonoObservation = true;
        lastMonoObservationMs = now;
    }

    public void registerPendingSubscribe(String requestId, String tvId, long previousSubscriptionGeneration,
            boolean watchAlong) {
        registerPendingSubscribe(requestId, tvId, previousSubscriptionGeneration, watchAlong,
                DEFAULT_LIFECYCLE_TIMEOUT_MS);
    }

    /**
     * Records a sent {@code Unsubscribe}. Only valid from {@code SUBSCRIBED};
     * while pending, new subscribes, operation frames and clock pings are
     * blocked by the lifecycle guards. Confirmation is
     * {@link #onConfirmedUnsubscribe(String)}.
     */
    public void registerPendingUnsubscribe(String requestId, String tvId, long expectedSubscriptionGeneration,
            long timeoutMs) {
        long now = monotonicClockMs.getAsLong();
        pollLifecycleTimeout(now);
        TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
        TvStateAnchorFrame.requireNonBlankWithin(tvId, "tvId", 64);
        if (expectedSubscriptionGeneration < 1) {
            throw new IllegalArgumentException("expectedSubscriptionGeneration must be >= 1");
        }
        long deadline = deadlineFromTimeout(now, timeoutMs);
        if (lifecycleState != LifecycleState.SUBSCRIBED || !subscribed) {
            throw new IllegalStateException("cannot register an unsubscribe from " + lifecycleState);
        }
        pendingUnsubscribe = new PendingUnsubscribe(requestId, tvId, expectedSubscriptionGeneration, deadline);
        lifecycleState = LifecycleState.UNSUBSCRIBE_PENDING;
        hasLastMonoObservation = true;
        lastMonoObservationMs = now;
    }

    public void registerPendingUnsubscribe(String requestId, String tvId, long expectedSubscriptionGeneration) {
        registerPendingUnsubscribe(requestId, tvId, expectedSubscriptionGeneration,
                DEFAULT_LIFECYCLE_TIMEOUT_MS);
    }

    private static long deadlineFromTimeout(long nowMonoMs, long timeoutMs) {
        if (timeoutMs < MIN_LIFECYCLE_TIMEOUT_MS || timeoutMs > MAX_LIFECYCLE_TIMEOUT_MS) {
            throw new IllegalArgumentException("timeoutMs must be in " + MIN_LIFECYCLE_TIMEOUT_MS
                    + ".." + MAX_LIFECYCLE_TIMEOUT_MS);
        }
        return nowMonoMs > Long.MAX_VALUE - timeoutMs ? Long.MAX_VALUE : nowMonoMs + timeoutMs;
    }

    /**
     * Deadline check, to be called every tick and before processing any
     * {@code FTV1}/{@code FTC1}/{@code FTK1} frame (the entry points here call
     * it themselves). A pending subscribe/unsubscribe whose deadline has been
     * reached, or whose monotonic clock retreated so the deadline can no
     * longer be recomputed, enters {@code RECONNECT_REQUIRED} without any
     * generation guess. Returns true when that transition happened. An
     * awaiting-registration resubscribe has no deadline yet and never polls out.
     */
    public boolean pollLifecycleTimeout(long nowMonoMs) {
        if (lifecycleState == LifecycleState.SUBSCRIBE_PENDING && pendingSubscribe != null
                && !pendingSubscribe.awaitingRegistration()) {
            if (isMonoRetreat(nowMonoMs) || nowMonoMs >= pendingSubscribe.deadlineMonoMs()) {
                enterReconnectRequired();
                return true;
            }
            hasLastMonoObservation = true;
            lastMonoObservationMs = nowMonoMs;
            return false;
        }
        if (lifecycleState == LifecycleState.UNSUBSCRIBE_PENDING && pendingUnsubscribe != null) {
            if (isMonoRetreat(nowMonoMs) || nowMonoMs >= pendingUnsubscribe.deadlineMonoMs()) {
                enterReconnectRequired();
                return true;
            }
            hasLastMonoObservation = true;
            lastMonoObservationMs = nowMonoMs;
            return false;
        }
        return false;
    }

    /**
     * Terminal transition for indeterminate outcomes: clears every
     * subscription-scoped field. Connection binding
     * ({@code connectionBound}/{@code activeConnectionId}/
     * {@code lastConfirmedSubGen}) and the connection-wide offset estimate
     * are intentionally retained; only {@link #onConfirmedDisconnect()} resets them.
     */
    public void enterReconnectRequired() {
        lifecycleState = LifecycleState.RECONNECT_REQUIRED;
        subscribed = false;
        hasAppliedInitialSnapshot = false;
        activeTvId = null;
        activeWatchAlong = false;
        activeSubscriptionGeneration = 0L;
        activeTimelineGeneration = 0L;
        lastAppliedStateRevision = -1L;
        lastAppliedContentKey = null;
        lastQueueRevision = -1L;
        lastExplicitSeekSeq = -1L;
        pendingSubscribe = null;
        pendingUnsubscribe = null;
        lastAppliedInitialResponseKey = null;
        pendingPings.clear();
        sentOperationRequestIds.clear();
        hasLastHardSeek = false;
        lastHardSeekMonoMs = 0L;
    }

    /**
     * Applies a confirmed unsubscribe (correlated
     * {@code TvActionResultFrame(accepted=true)} for the pending request):
     * clears all subscription state to {@code IDLE_UNSUBSCRIBED} while
     * retaining connection binding, {@code lastConfirmedSubGen} and the
     * offset estimate.
     */
    public void onConfirmedUnsubscribe(String confirmedRequestId) {
        if (confirmedRequestId == null || lifecycleState != LifecycleState.UNSUBSCRIBE_PENDING
                || pendingUnsubscribe == null || !pendingUnsubscribe.requestId().equals(confirmedRequestId)) {
            throw new IllegalStateException("no matching pending unsubscribe for confirmation");
        }
        subscribed = false;
        activeTvId = null;
        activeWatchAlong = false;
        activeSubscriptionGeneration = 0L;
        activeTimelineGeneration = 0L;
        lastAppliedStateRevision = -1L;
        lastAppliedContentKey = null;
        lastQueueRevision = -1L;
        lastExplicitSeekSeq = -1L;
        hasAppliedInitialSnapshot = false;
        pendingUnsubscribe = null;
        pendingSubscribe = null;
        lastAppliedInitialResponseKey = null;
        pendingPings.clear();
        sentOperationRequestIds.clear();
        hasLastHardSeek = false;
        lastHardSeekMonoMs = 0L;
        lifecycleState = LifecycleState.IDLE_UNSUBSCRIBED;
    }

    /** Real disconnect completed: full reset (including connection binding and offset estimate). */
    public void onConfirmedDisconnect() {
        lifecycleState = LifecycleState.IDLE_UNSUBSCRIBED;
        connectionBound = false;
        activeConnectionId = null;
        lastConfirmedSubGen = 0L;
        subscribed = false;
        activeTvId = null;
        activeWatchAlong = false;
        activeSubscriptionGeneration = 0L;
        activeTimelineGeneration = 0L;
        hasAppliedInitialSnapshot = false;
        lastAppliedStateRevision = -1L;
        lastAppliedContentKey = null;
        lastQueueRevision = -1L;
        lastExplicitSeekSeq = -1L;
        lastAppliedInitialResponseKey = null;
        pendingSubscribe = null;
        pendingUnsubscribe = null;
        pendingPings.clear();
        sentOperationRequestIds.clear();
        hasLastHardSeek = false;
        lastHardSeekMonoMs = 0L;
        resetOffsetEstimate();
        hasLastMonoObservation = false;
        lastMonoObservationMs = 0L;
    }

    /**
     * Records a sent subscription-scoped operation ({@code requestId} of a
     * playback/queue/page/sync-query {@code FTC1} frame) so a later
     * {@link TvActionResultFrame} can be correlated against the sent-operation
     * ledger. Bounded (eldest entries are evicted past the cap).
     */
    public void registerSentOperation(String requestId) {
        TvStateAnchorFrame.requireNonBlankWithin(requestId, "requestId", 64);
        sentOperationRequestIds.remove(requestId);
        sentOperationRequestIds.add(requestId);
        while (sentOperationRequestIds.size() > MAX_SENT_OPERATION_LEDGER) {
            sentOperationRequestIds.remove(sentOperationRequestIds.iterator().next());
        }
    }

    public boolean hasSentOperation(String requestId) {
        return requestId != null && sentOperationRequestIds.contains(requestId);
    }

    // ---- TvActionResultFrame dispatch (5 states, exclusive) ----

    public ActionResultDisposition onActionResult(TvActionResultFrame frame) {
        return onActionResult(frame, null, DEFAULT_LIFECYCLE_TIMEOUT_MS);
    }

    /**
     * Dispatches one S2C result frame. Uncorrelated frames (unknown
     * {@code requestId}, absent from the sent-operation ledger while
     * subscribed, or a mismatched bound {@code connectionId}) and every frame
     * in {@code IDLE_UNSUBSCRIBED}/{@code RECONNECT_REQUIRED} are discarded
     * with zero state change. In {@code SUBSCRIBED}, a correlated
     * {@code RESYNC_RESUBSCRIBE_REQUIRED} moves to {@code SUBSCRIBE_PENDING}:
     * pass the freshly issued subscribe {@code requestId} (and its timeout)
     * via the extra parameters to register it immediately, or register it
     * right afterwards with {@link #registerPendingSubscribe}.
     */
    public ActionResultDisposition onActionResult(TvActionResultFrame frame,
            String resubscribeRequestIdOrNull, long resubscribeTimeoutMs) {
        Objects.requireNonNull(frame, "frame");
        pollLifecycleTimeout(monotonicClockMs.getAsLong());
        boolean connectionMismatch = connectionBound && !frame.connectionId().equals(activeConnectionId);
        return switch (lifecycleState) {
            case IDLE_UNSUBSCRIBED, RECONNECT_REQUIRED -> ActionResultDisposition.IGNORED;
            case SUBSCRIBE_PENDING -> {
                if (connectionMismatch || pendingSubscribe == null || pendingSubscribe.awaitingRegistration()
                        || !frame.requestId().equals(pendingSubscribe.requestId())) {
                    yield ActionResultDisposition.IGNORED;
                }
                if (frame.accepted()) {
                    // A subscribe is answered by the correlated initial FTV1 only;
                    // an accepted result here is bogus and changes nothing.
                    yield ActionResultDisposition.IGNORED;
                }
                if (frame.rejectionCode() == TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED) {
                    enterReconnectRequired();
                    yield ActionResultDisposition.RECONNECT_REQUIRED;
                }
                // Any other rejection (19 codes): prior subscription is frozen
                // intact, so restoring is just dropping the pending record.
                LifecycleState prior = pendingSubscribe.priorState();
                pendingSubscribe = null;
                lifecycleState = prior;
                yield ActionResultDisposition.SUBSCRIBE_REJECTED_RESTORED_PRIOR;
            }
            case UNSUBSCRIBE_PENDING -> {
                if (connectionMismatch || pendingUnsubscribe == null
                        || !frame.requestId().equals(pendingUnsubscribe.requestId())) {
                    yield ActionResultDisposition.IGNORED;
                }
                if (frame.accepted()) {
                    onConfirmedUnsubscribe(frame.requestId());
                    yield ActionResultDisposition.UNSUBSCRIBE_CONFIRMED;
                }
                enterReconnectRequired();
                yield ActionResultDisposition.RECONNECT_REQUIRED;
            }
            case SUBSCRIBED -> {
                if (connectionMismatch || !sentOperationRequestIds.contains(frame.requestId())) {
                    yield ActionResultDisposition.IGNORED;
                }
                sentOperationRequestIds.remove(frame.requestId());
                if (frame.accepted()) {
                    yield ActionResultDisposition.OPERATION_ACCEPTED;
                }
                yield switch (frame.rejectionCode()) {
                    case RESYNC_RESUBSCRIBE_REQUIRED -> {
                        enterResubscribePending(resubscribeRequestIdOrNull, resubscribeTimeoutMs);
                        yield ActionResultDisposition.RESUBSCRIBE_REQUIRED;
                    }
                    case STALE_SUBSCRIPTION_GENERATION, SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED,
                            TV_NOT_ACTIVE -> {
                        enterReconnectRequired();
                        yield ActionResultDisposition.RECONNECT_REQUIRED;
                    }
                    default -> ActionResultDisposition.OPERATION_REJECTED_STAY_SUBSCRIBED;
                };
            }
        };
    }

    private void enterResubscribePending(String resubscribeRequestIdOrNull, long resubscribeTimeoutMs) {
        long now = monotonicClockMs.getAsLong();
        if (resubscribeRequestIdOrNull == null) {
            pendingSubscribe = new PendingSubscribe(null, activeTvId, lastConfirmedSubGen,
                    activeWatchAlong, Long.MAX_VALUE, LifecycleState.SUBSCRIBED, true);
        } else {
            TvStateAnchorFrame.requireNonBlankWithin(resubscribeRequestIdOrNull, "requestId", 64);
            long deadline = deadlineFromTimeout(now, resubscribeTimeoutMs);
            pendingSubscribe = new PendingSubscribe(resubscribeRequestIdOrNull, activeTvId, lastConfirmedSubGen,
                    activeWatchAlong, deadline, LifecycleState.SUBSCRIBED, false);
        }
        lifecycleState = LifecycleState.SUBSCRIBE_PENDING;
        if (!pendingSubscribe.awaitingRegistration()) {
            hasLastMonoObservation = true;
            lastMonoObservationMs = now;
        }
    }

    // ---- clock ping/pong ----

    public void registerPing(String pingId, long localTtlMs) {
        pollLifecycleTimeout(monotonicClockMs.getAsLong());
        if (pingId == null || pingId.isBlank()) {
            throw new IllegalArgumentException("pingId must not be blank");
        }
        if (localTtlMs <= 0L) {
            throw new IllegalArgumentException("localTtlMs must be positive");
        }
        if (lifecycleState != LifecycleState.SUBSCRIBED || !subscribed) {
            throw new IllegalStateException("clock pings require lifecycleState == SUBSCRIBED && subscribed");
        }
        long now = monotonicClockMs.getAsLong();
        if (isMonoRetreat(now)) {
            resetOffsetEstimate();
            pendingPings.clear();
            hasLastHardSeek = false;
            lastHardSeekMonoMs = 0L;
        }
        long deadline = now > Long.MAX_VALUE - localTtlMs ? Long.MAX_VALUE : now + localTtlMs;
        pendingPings.put(pingId, new PendingPing(activeSubscriptionGeneration, now, deadline));
        hasLastMonoObservation = true;
        lastMonoObservationMs = now;
    }

    /**
     * Consumes a pong sample. Returns true only when the lifecycle is
     * {@code SUBSCRIBED && subscribed}, the ping id, subscription generation,
     * client send time, local deadline, mono-clock sanity and the
     * {@code 0..5000ms} RTT bound all pass and the offset estimate was updated.
     */
    public boolean observePong(TvClockPongFrame pong) {
        pollLifecycleTimeout(monotonicClockMs.getAsLong());
        if (pong == null || lifecycleState != LifecycleState.SUBSCRIBED || !subscribed || !connectionBound) {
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
            hasLastHardSeek = false;
            lastHardSeekMonoMs = 0L;
            hasLastMonoObservation = true;
            lastMonoObservationMs = now;
            return false;
        }
        if (now - pending.clientSendMonoMs() > MONO_JUMP_THRESHOLD_MS) {
            // Forward jump while a pong was outstanding: contradicting evidence.
            resetOffsetEstimate();
            pendingPings.clear();
            hasLastHardSeek = false;
            lastHardSeekMonoMs = 0L;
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
            hasLastHardSeek = false;
            lastHardSeekMonoMs = 0L;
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

    // ---- anchor evaluation: exclusive C1-dup/C1/C2/C3/C4..C11 table ----

    public Result evaluate(TvStateAnchorFrame anchor, long actualLocalPosMs) {
        Objects.requireNonNull(anchor, "anchor");
        long nowMono = monotonicClockMs.getAsLong();
        pollLifecycleTimeout(nowMono);
        TvStateContentKey contentKey = TvStateContentKey.fromAnchor(anchor);
        boolean initialFrame = !anchor.subscribeRequestIdOrEmpty().isEmpty();

        if (initialFrame) {
            // C1-dup: exact resend of the adopted initial response while subscribed.
            if (lifecycleState == LifecycleState.SUBSCRIBED && subscribed && hasAppliedInitialSnapshot
                    && lastAppliedInitialResponseKey != null) {
                InitialResponseKey adopted = lastAppliedInitialResponseKey;
                if (adopted.connectionId().equals(anchor.connectionId())
                        && adopted.tvId().equals(anchor.tvId())
                        && adopted.subscribeRequestIdOrEmpty().equals(anchor.subscribeRequestIdOrEmpty())
                        && adopted.previousSubscriptionGeneration() == anchor.previousSubscriptionGeneration()
                        && adopted.subscriptionGeneration() == anchor.subscriptionGeneration()
                        && adopted.timelineGeneration() == anchor.timelineGeneration()
                        && adopted.stateRevision() == anchor.stateRevision()
                        && adopted.queueRevision() == anchor.queueRevision()
                        && adopted.contentKey().equals(contentKey)) {
                    return new Result(Mode.IDEMPOTENT_NOOP, 1.0d, -1L, 0L);
                }
            }
            // C1: every non-correlated initial response is discarded unchanged.
            boolean generationOk = anchor.previousSubscriptionGeneration() != Long.MAX_VALUE
                    && anchor.subscriptionGeneration() == anchor.previousSubscriptionGeneration() + 1;
            if (lifecycleState != LifecycleState.SUBSCRIBE_PENDING || pendingSubscribe == null
                    || pendingSubscribe.awaitingRegistration()
                    || !anchor.subscribeRequestIdOrEmpty().equals(pendingSubscribe.requestId())
                    || !anchor.tvId().equals(pendingSubscribe.tvId())
                    || anchor.previousSubscriptionGeneration() != pendingSubscribe.previousSubscriptionGeneration()
                    || !generationOk
                    || (connectionBound && !anchor.connectionId().equals(activeConnectionId))) {
                return new Result(Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, 1.0d, -1L, 0L);
            }
            // C2: correlated initial response — adopt atomically at this single boundary.
            return adoptInitialSnapshot(anchor, contentKey, actualLocalPosMs, nowMono);
        }

        // C3: ordinary anchors apply only to a confirmed subscription.
        if (lifecycleState != LifecycleState.SUBSCRIBED || !subscribed || !hasAppliedInitialSnapshot) {
            return new Result(Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT, 1.0d, -1L, 0L);
        }
        // C4: context (connection / tv / subscription / timeline floor) must match.
        if (!connectionBound || !anchor.connectionId().equals(activeConnectionId)
                || !anchor.tvId().equals(activeTvId)
                || anchor.subscriptionGeneration() != activeSubscriptionGeneration
                || anchor.timelineGeneration() < activeTimelineGeneration) {
            return new Result(Mode.IGNORE_STALE_CONTEXT, 1.0d, -1L, 0L);
        }

        boolean sameTimeline = anchor.timelineGeneration() == activeTimelineGeneration;
        // C5: state revision regressed (a queue-only advance never rescues it).
        if (sameTimeline && anchor.stateRevision() < lastAppliedStateRevision) {
            return new Result(Mode.IGNORE_STALE_REVISION, 1.0d, -1L, 0L);
        }
        if (sameTimeline && anchor.stateRevision() == lastAppliedStateRevision) {
            // C6: same version, different content.
            if (!contentKey.equals(lastAppliedContentKey)) {
                return new Result(Mode.CONFLICT_RESYNC_REQUIRED, 1.0d, -1L, 0L);
            }
            // C7: duplicate / queue regress — never roll back.
            if (anchor.queueRevision() <= lastQueueRevision) {
                return new Result(Mode.IDEMPOTENT_NOOP, 1.0d, -1L, 0L);
            }
            // C8: queue-only advance; playback anchor and clock untouched.
            applyMonoRetreatReset(nowMono);
            lastQueueRevision = anchor.queueRevision();
            return new Result(Mode.QUEUE_ONLY_UPDATE, 1.0d, -1L, 0L);
        }
        // C9: new state revision carrying an older queue revision.
        if (sameTimeline && anchor.stateRevision() > lastAppliedStateRevision
                && anchor.queueRevision() < lastQueueRevision) {
            return new Result(Mode.CONFLICT_RESYNC_REQUIRED, 1.0d, -1L, 0L);
        }
        boolean timelineProgressed = anchor.timelineGeneration() > activeTimelineGeneration;
        // C10: timeline advanced without consistent state/queue advance.
        if (timelineProgressed && (anchor.stateRevision() <= lastAppliedStateRevision
                || anchor.queueRevision() < lastQueueRevision)) {
            return new Result(Mode.CONFLICT_RESYNC_REQUIRED, 1.0d, -1L, 0L);
        }
        // C11: consistent advance (same timeline + newer state, or newer timeline + newer state).
        boolean consistentAdvance = anchor.stateRevision() > lastAppliedStateRevision
                && anchor.queueRevision() >= lastQueueRevision
                && (sameTimeline || timelineProgressed);
        if (!consistentAdvance) {
            return new Result(Mode.IGNORE_STALE_REVISION, 1.0d, -1L, 0L);
        }
        boolean explicitSeekUpdated = anchor.explicitSeekSeq() > lastExplicitSeekSeq;
        applyMonoRetreatReset(nowMono);
        Result result = correctionResult(anchor, actualLocalPosMs, nowMono,
                timelineProgressed || explicitSeekUpdated);
        activeTimelineGeneration = anchor.timelineGeneration();
        lastAppliedStateRevision = anchor.stateRevision();
        lastQueueRevision = anchor.queueRevision();
        lastAppliedContentKey = contentKey;
        if (anchor.explicitSeekSeq() > lastExplicitSeekSeq) {
            lastExplicitSeekSeq = anchor.explicitSeekSeq();
        }
        hasLastMonoObservation = true;
        lastMonoObservationMs = nowMono;
        return result;
    }

    private Result adoptInitialSnapshot(TvStateAnchorFrame anchor, TvStateContentKey contentKey,
            long actualLocalPosMs, long nowMono) {
        boolean hasAppliedBefore = hasAppliedInitialSnapshot;
        TvStateContentKey priorContentKey = lastAppliedContentKey;
        boolean mediaSwitched = hasAppliedBefore && priorContentKey != null
                && !Objects.equals(priorContentKey.currentMedia(), contentKey.currentMedia());
        boolean discontinuity = !hasAppliedBefore || mediaSwitched;

        // C2 resets hard-seek tracking and pending pings, and replaces every
        // baseline unconditionally (no max comparison against the old values).
        applyMonoRetreatReset(nowMono);
        pendingPings.clear();
        hasLastHardSeek = false;
        lastHardSeekMonoMs = 0L;
        sentOperationRequestIds.clear();

        Result result = correctionResult(anchor, actualLocalPosMs, nowMono, discontinuity);

        connectionBound = true;
        activeConnectionId = anchor.connectionId();
        lastConfirmedSubGen = anchor.subscriptionGeneration();
        lifecycleState = LifecycleState.SUBSCRIBED;
        subscribed = true;
        activeTvId = pendingSubscribe.tvId();
        activeWatchAlong = pendingSubscribe.watchAlong();
        activeSubscriptionGeneration = anchor.subscriptionGeneration();
        activeTimelineGeneration = anchor.timelineGeneration();
        lastAppliedStateRevision = anchor.stateRevision();
        lastQueueRevision = anchor.queueRevision();
        lastAppliedContentKey = contentKey;
        lastExplicitSeekSeq = anchor.explicitSeekSeq();
        hasAppliedInitialSnapshot = true;
        pendingSubscribe = null;
        lastAppliedInitialResponseKey = InitialResponseKey.of(anchor, contentKey);
        hasLastMonoObservation = true;
        lastMonoObservationMs = nowMono;
        return result;
    }

    /**
     * The symmetric 4-stage correction branch shared by C2 and C11:
     * (1) IDLE / no media / BUFFERING / ERROR → STOPPED_OR_HOLD;
     * (2) PAUSED → HARD_SEEK only for a known-duration seekable non-live
     * media at a discontinuity or large drift, otherwise HOLD
     * (never SOFT_ADJUST / LIVE_PASSTHROUGH);
     * (3) PLAYING without a known duration → LIVE_PASSTHROUGH iff
     * {@code liveHint}, else HOLD;
     * (4) PLAYING known-duration → HARD_SEEK at a discontinuity or large
     * drift (cooldown-gated), SOFT_ADJUST at mid drift, HOLD in tolerance.
     */
    private Result correctionResult(TvStateAnchorFrame anchor, long actualLocalPosMs, long nowMono,
            boolean discontinuity) {
        long expectedPosMs = expectedPositionMs(anchor, nowMono);
        long driftMs = expectedPosMs - actualLocalPosMs;
        long absDrift = Math.abs(driftMs);
        TvSharedMediaView media = anchor.currentMedia();
        boolean known = isKnownDurationSeekableNonLive(media);

        if (anchor.playState() == TvStateAnchorFrame.PlayState.IDLE || media == null
                || anchor.playState() == TvStateAnchorFrame.PlayState.BUFFERING
                || anchor.playState() == TvStateAnchorFrame.PlayState.ERROR) {
            return new Result(Mode.STOPPED_OR_HOLD, 0.0d, -1L, driftMs);
        }
        if (anchor.playState() == TvStateAnchorFrame.PlayState.PAUSED) {
            if (known && (discontinuity || absDrift > SOFT_THRESHOLD_MS)) {
                markHardSeek(nowMono);
                return new Result(Mode.HARD_SEEK, 0.0d, expectedPosMs, driftMs);
            }
            return new Result(Mode.HOLD, 0.0d, -1L, driftMs);
        }
        // PLAYING
        if (!known) {
            return new Result(media.liveHint() ? Mode.LIVE_PASSTHROUGH : Mode.HOLD, 1.0d, -1L, driftMs);
        }
        if (discontinuity) {
            markHardSeek(nowMono);
            return new Result(Mode.HARD_SEEK, 1.0d, expectedPosMs, driftMs);
        }
        if (absDrift <= HOLD_THRESHOLD_MS) {
            return new Result(Mode.HOLD, 1.0d, -1L, driftMs);
        }
        if (absDrift <= SOFT_THRESHOLD_MS) {
            return new Result(Mode.SOFT_ADJUST, softRate(driftMs), -1L, driftMs);
        }
        if (!hasLastHardSeek || nowMono - lastHardSeekMonoMs >= HARD_SEEK_COOLDOWN_MS) {
            markHardSeek(nowMono);
            return new Result(Mode.HARD_SEEK, 1.0d, expectedPosMs, driftMs);
        }
        return new Result(Mode.SOFT_ADJUST, softRate(driftMs), -1L, driftMs);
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

    private void markHardSeek(long nowMono) {
        hasLastHardSeek = true;
        lastHardSeekMonoMs = nowMono;
    }

    /** True only for a backwards mono-clock move versus the last observation. */
    private boolean isMonoRetreat(long nowMono) {
        return hasLastMonoObservation && nowMono < lastMonoObservationMs;
    }

    /** On mono retreat the offset estimate, pending pings and hard-seek tracking are all dropped. */
    private void applyMonoRetreatReset(long nowMono) {
        if (isMonoRetreat(nowMono)) {
            resetOffsetEstimate();
            pendingPings.clear();
            hasLastHardSeek = false;
            lastHardSeekMonoMs = 0L;
        }
    }

    private void resetOffsetEstimate() {
        hasOffsetEstimate = false;
        estimatedServerMinusMonoMs = 0.0d;
    }

    /**
     * Known-duration seekable non-live condition shared by the C2/C11
     * branches: only such media may be auto-seeked or rate-corrected.
     */
    public static boolean isKnownDurationSeekableNonLive(TvSharedMediaView media) {
        return media != null && media.durationSec() > 0
                && media.seekability() == TvMediaReference.Seekability.SEEKABLE
                && !media.liveHint();
    }

    // ---- inspection (deterministic tests / diagnostics) ----

    public LifecycleState lifecycleState() {
        return lifecycleState;
    }

    public boolean isBound() {
        return connectionBound;
    }

    public boolean connectionBound() {
        return connectionBound;
    }

    public String activeConnectionId() {
        return activeConnectionId;
    }

    public boolean subscribed() {
        return subscribed;
    }

    public boolean isSubscribed() {
        return subscribed;
    }

    public String activeTvId() {
        return activeTvId;
    }

    public boolean activeWatchAlong() {
        return activeWatchAlong;
    }

    public long activeSubscriptionGeneration() {
        return activeSubscriptionGeneration;
    }

    public long lastConfirmedSubGen() {
        return lastConfirmedSubGen;
    }

    public long lastConfirmedSubscriptionGeneration() {
        return lastConfirmedSubGen;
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

    public TvStateContentKey lastAppliedContentKey() {
        return lastAppliedContentKey;
    }

    public long lastQueueRevision() {
        return lastQueueRevision;
    }

    public long lastExplicitSeekSeq() {
        return lastExplicitSeekSeq;
    }

    public boolean hasPendingSubscribe() {
        return pendingSubscribe != null;
    }

    public boolean hasPendingUnsubscribe() {
        return pendingUnsubscribe != null;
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
