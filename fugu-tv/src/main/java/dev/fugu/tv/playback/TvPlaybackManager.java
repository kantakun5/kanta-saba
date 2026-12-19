package dev.fugu.tv.playback;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvFurnitureGeometry;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvPlaybackAction;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvStrictJson;
import dev.fugu.tv.core.sync.TvSyncClock;
import dev.fugu.tv.catalog.TvPublicHistoryStore;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.LifecycleState;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Playback / queue mutation authority (design section 5.1). Every mutation is
 * submitted to the single {@code tv-db-writer} FIFO and linearized there
 * (see {@link TvLinearizer}); the Paper main thread never waits for the DB.
 *
 * <p>The pure {@link #decide} function encodes the 16-trigger consequence
 * table (restart IDLE reset, read-only restart, explicit/unspecified PLAY,
 * resume, pause, stop, seek, set-rate, manual NEXT, PREVIOUS refusal, known-
 * duration auto-advance, queue operations, permission mode, and the
 * permission/remote/read-only refusal row). Expected-version CAS is checked
 * against the in-transaction snapshot: timeline+state for playback, plus
 * queue for consuming PLAY/NEXT (3-version simultaneous CAS), queue-only for
 * enqueue/remove/clear, and timeline+state for permission-mode changes.</p>
 */
public final class TvPlaybackManager implements TvActorSessionRegistry.EpochInvalidationSink {

    public enum Operation {
        NONE,
        PLAY_EXPLICIT,
        PLAY_OR_RESUME,
        RESUME_ONLY,
        PAUSE,
        STOP,
        SEEK,
        SET_RATE,
        NEXT,
        PREVIOUS,
        AUTO_ADVANCE
    }

    public enum Linearization {
        COMMITTED,
        INVALIDATED_BEFORE_LINEARIZATION,
        COMMIT_UNKNOWN,
        REJECTED_BEFORE_TX,
        READONLY_REJECTED
    }

    /** Wallet of expected versions; a null component means "use the in-transaction current value". */
    public record ExpectedVersions(Long timeline, Long stateRevision, Long queueRevision) {
        public static ExpectedVersions current() {
            return new ExpectedVersions(null, null, null);
        }

        public static ExpectedVersions of(long timeline, long stateRevision, Long queueRevision) {
            return new ExpectedVersions(timeline, stateRevision, queueRevision);
        }
    }

    public record PlaybackSnapshot(
            String tvId, String ownerUuid, String ownerName, String world, String worldUuid,
            int x, int y, int z, TvFacing facing, TvSizeType sizeType, TvMountType mountType,
            TvStateAnchorFrame.PermissionMode permissionMode,
            TvStateAnchorFrame.PlayState playState, TvSharedMediaView currentMedia,
            long anchorVideoPosMs, long anchorServerEpochMs, double playbackRate, long explicitSeekSeq,
            long timelineGeneration, long stateRevision, long queueRevision, long rowVersion, String state) {

        public TvStateAnchorFrame toAnchorFrame(String connectionId, long subscriptionGeneration,
                String subscribeRequestIdOrEmpty, long previousSubscriptionGeneration,
                int queueLength, int viewerCount) {
            return new TvStateAnchorFrame(
                    connectionId, tvId, subscriptionGeneration, stateRevision, timelineGeneration,
                    queueRevision, explicitSeekSeq, world, x + 0.5d, y + 0.5d, z + 0.5d,
                    facing, sizeType, mountType, ownerUuid, ownerName, permissionMode, playState,
                    currentMedia, anchorVideoPosMs, anchorServerEpochMs, playbackRate,
                    queueLength, viewerCount, subscribeRequestIdOrEmpty, previousSubscriptionGeneration);
        }
    }

    public record QueueItem(long seq, TvSharedMediaView view, String addedByUuid, long addedAtMs) {}

    public record TvAnchor(String world, double x, double y, double z) {}

    /**
     * Pure trigger decision. Deltas are applied by the manager in one
     * conditional update; a rejected decision carries all-zero deltas and a
     * zero consumption count (no version bump, no queue consumption).
     */
    public record Decision(
            boolean accepted, TvRejectionCode rejection, Operation operation,
            TvStateAnchorFrame.PlayState newPlayState, TvSharedMediaView newMedia,
            long anchorVideoPosMs, long anchorServerEpochMs, double playbackRate, long explicitSeekSeqAfter,
            int consumeCount, int timelineDelta, int stateDelta, int queueDelta, String detail) {}

    /**
     * @param suppressIndividualSuccess case B: committed, but the lease was
     *     revoked after the linearization point, so the individual success
     *     reply to that actor must be suppressed (broadcast to other
     *     subscribers still happens). Also true for COMMIT_UNKNOWN (no reply
     *     and no broadcast at all).
     */
    public record MutationOutcome(
            boolean committed, boolean accepted, TvRejectionCode rejectionCode,
            Linearization linearization, boolean suppressIndividualSuccess, String detail,
            PlaybackSnapshot after, int consumedCount) {
        public static MutationOutcome rejected(TvRejectionCode code, Linearization lin, String detail,
                PlaybackSnapshot after) {
            return new MutationOutcome(false, false, code, lin, false, detail, after, 0);
        }
    }

    private final Supplier<TvDatabase> dbSupplier;
    private final TvDbWriter writer;
    private final int queueMaxTotal;
    private final int queueMaxPerNonOwner;
    private final BooleanSupplier readOnlySupplier;
    private volatile Runnable afterSecondLeaseCheckHook;
    /** Optional lifecycle gate (wired by the plugin): DRAINING/paused rejects new work in executeOnWriter. */
    private volatile DispatchGate dispatchGate;
    /** Main-thread read cache: snapshots/queues are repopulated on the writer thread only. */
    private final ConcurrentHashMap<String, PlaybackSnapshot> snapshotCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<QueueItem>> queueCache = new ConcurrentHashMap<>();
    private final AtomicBoolean cacheWarmed = new AtomicBoolean(false);
    /** Last async-refresh submission per tvId (cold-miss throttle; main thread never reads DB sync). */
    private final ConcurrentHashMap<String, Long> asyncRefreshSubmittedAtMs = new ConcurrentHashMap<>();
    /** TVs with an unresolved COMMIT_UNKNOWN outcome: later operations stay quarantined. */
    private final ConcurrentHashMap<String, UnknownCommit> unknownCommits = new ConcurrentHashMap<>();
    /** Fired (writer thread) when a quarantined unknown outcome is later confirmed committed. */
    private volatile Consumer<String> unknownCommitConfirmedListener = tvId -> {};
    /** Optional public-history recording (B-234b-2); null on any component disables it entirely. */
    private volatile TvPublicHistoryStore publicHistoryStore;
    private volatile Supplier<TvPluginConfig> publicHistoryConfigSupplier;
    private volatile BooleanSupplier publicHistoryVerifyCompiledSupplier;

    public TvPlaybackManager(TvDatabase db, TvDbWriter writer) {
        this(() -> db, writer, 50, 10, null);
    }

    public TvPlaybackManager(Supplier<TvDatabase> dbSupplier, TvDbWriter writer,
            int queueMaxTotal, int queueMaxPerNonOwner) {
        this(dbSupplier, writer, queueMaxTotal, queueMaxPerNonOwner, null);
    }

    public TvPlaybackManager(Supplier<TvDatabase> dbSupplier, TvDbWriter writer,
            int queueMaxTotal, int queueMaxPerNonOwner, BooleanSupplier readOnlySupplier) {
        this.dbSupplier = dbSupplier;
        this.writer = writer;
        this.queueMaxTotal = Math.max(1, queueMaxTotal);
        this.queueMaxPerNonOwner = Math.max(0, queueMaxPerNonOwner);
        this.readOnlySupplier = readOnlySupplier;
    }

    /** Deterministic concurrency test seam, invoked after the linearization check passes. */
    public void setAfterSecondLeaseCheckHook(Runnable hook) {
        this.afterSecondLeaseCheckHook = hook;
    }

    /** Wires the lifecycle gate; when set, executeOnWriter rejects work unless RUNNING and not paused. */
    public void setDispatchGate(DispatchGate gate) {
        this.dispatchGate = gate;
    }

    /** Listener fired when a quarantined COMMIT_UNKNOWN is later confirmed committed (sync broadcast). */
    public void setUnknownCommitConfirmedListener(Consumer<String> listener) {
        this.unknownCommitConfirmedListener = listener == null ? tvId -> {} : listener;
    }

    /**
     * Wires shared public-history recording (B-234b-2, plan section 2.7). Any
     * null component disables recording entirely (the pre-2B default); existing
     * constructors and playback behavior are otherwise unchanged.
     */
    public void setPublicHistory(TvPublicHistoryStore store, Supplier<TvPluginConfig> configSupplier,
            BooleanSupplier verifyCompiledSupplier) {
        if (store == null || configSupplier == null || verifyCompiledSupplier == null) {
            this.publicHistoryStore = null;
            this.publicHistoryConfigSupplier = null;
            this.publicHistoryVerifyCompiledSupplier = null;
            return;
        }
        this.publicHistoryStore = store;
        this.publicHistoryConfigSupplier = configSupplier;
        this.publicHistoryVerifyCompiledSupplier = verifyCompiledSupplier;
    }

    /**
     * Pending readback signature for one unresolved COMMIT_UNKNOWN outcome.
     * Resolution is keyed solely on the per-execution operation id recorded in
     * {@code tv_playback_op_log} inside the same transaction; row_version is
     * never used to infer a commit outcome.
     */
    record UnknownCommit(String opId, long atMs) {}

    /** Registers a quarantined unknown outcome keyed by operation id (writer-thread readback). */
    void putUnknownCommit(String tvId, String opId) {
        if (tvId != null && opId != null && !opId.isBlank()) {
            unknownCommits.put(tvId, new UnknownCommit(opId, System.currentTimeMillis()));
        }
    }

    public boolean isCommitUnknownQuarantined(String tvId) {
        return tvId != null && unknownCommits.containsKey(tvId);
    }

    /**
     * Full cache rebuild from the DB. Must run on the writer thread (the plugin
     * calls this inside its writer-side status refresh); never on the main thread.
     */
    public void refreshCacheFromDb() {
        TvDatabase db = dbSupplier == null ? null : dbSupplier.get();
        if (db == null) {
            return;
        }
        try {
            Map<String, PlaybackSnapshot> snaps = new ConcurrentHashMap<>();
            for (Map<String, Object> row : db.query("SELECT * FROM tv_installations")) {
                PlaybackSnapshot snap = mapSnapshot(row);
                snaps.put(snap.tvId(), snap);
            }
            Map<String, List<QueueItem>> queues = new ConcurrentHashMap<>();
            for (String tvId : snaps.keySet()) {
                queues.put(tvId, loadQueueDb(db, tvId));
            }
            snapshotCache.clear();
            snapshotCache.putAll(snaps);
            queueCache.clear();
            queueCache.putAll(queues);
            cacheWarmed.set(true);
        } catch (SQLException ignored) {
            // Keep the previous cache; the next writer-side refresh retries.
        }
    }

    private void cacheRefreshQuiet(TvDatabase db, String tvId) {
        try {
            PlaybackSnapshot snap = loadSnapshotDb(db, tvId);
            if (snap == null) {
                snapshotCache.remove(tvId);
                queueCache.remove(tvId);
                return;
            }
            snapshotCache.put(tvId, snap);
            queueCache.put(tvId, loadQueueDb(db, tvId));
        } catch (Throwable ignored) {
            snapshotCache.remove(tvId);
            queueCache.remove(tvId);
        }
    }

    public boolean isReadOnly() {
        try {
            if (readOnlySupplier != null) {
                return readOnlySupplier.getAsBoolean();
            }
            TvDatabase db = dbSupplier == null ? null : dbSupplier.get();
            return db != null && db.isReadOnly();
        } catch (Throwable e) {
            return true;
        }
    }

    // ---------------- pure decision logic (16 triggers) ----------------

    public static boolean isKnownDurationSeekableNonLive(TvSharedMediaView media) {
        return TvSyncClock.isKnownDurationSeekableNonLive(media);
    }

    public static long computedPositionMs(PlaybackSnapshot cur, long nowMs) {
        if (cur.playState() != TvStateAnchorFrame.PlayState.PLAYING || cur.currentMedia() == null) {
            return Math.max(0L, cur.anchorVideoPosMs());
        }
        long elapsed = Math.max(0L, nowMs - cur.anchorServerEpochMs());
        long pos = cur.anchorVideoPosMs() + (long) (elapsed * cur.playbackRate());
        if (isKnownDurationSeekableNonLive(cur.currentMedia())) {
            pos = Math.min(pos, cur.currentMedia().durationSec() * 1000L);
        }
        return Math.max(0L, pos);
    }

    private static Decision rejected(Operation op, PlaybackSnapshot cur, TvRejectionCode code, String detail) {
        return new Decision(false, code, op, cur.playState(), cur.currentMedia(), cur.anchorVideoPosMs(),
                cur.anchorServerEpochMs(), cur.playbackRate(), cur.explicitSeekSeq(), 0, 0, 0, 0, detail);
    }

    private static Decision accepted(Operation op, PlaybackSnapshot cur, TvStateAnchorFrame.PlayState state,
            TvSharedMediaView media, long anchorPos, long anchorEpoch, double rate, long seekSeq,
            int consume, int timelineDelta, int stateDelta, int queueDelta, String detail) {
        return new Decision(true, null, op, state, media, anchorPos, anchorEpoch, rate, seekSeq,
                consume, timelineDelta, stateDelta, queueDelta, detail);
    }

    public static Decision decide(Operation op, PlaybackSnapshot cur, List<QueueItem> queue,
            TvSharedMediaView explicitMedia, long targetVideoPosMs, double rate, long explicitSeekSeq,
            long nowMs) {
        var idle = TvStateAnchorFrame.PlayState.IDLE;
        var playing = TvStateAnchorFrame.PlayState.PLAYING;
        var paused = TvStateAnchorFrame.PlayState.PAUSED;
        List<QueueItem> q = queue == null ? List.of() : queue;
        return switch (op) {
            case PLAY_EXPLICIT -> {
                if (explicitMedia == null) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_FRAME, "play-explicit-media-required");
                }
                yield accepted(op, cur, playing, explicitMedia, 0L, nowMs, 1.0d, cur.explicitSeekSeq(),
                        0, 0, 1, 0, "play-explicit");
            }
            case PLAY_OR_RESUME -> {
                if (cur.playState() == idle) {
                    if (q.isEmpty()) {
                        yield rejected(op, cur, TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, "play-empty-queue");
                    }
                    yield accepted(op, cur, playing, q.get(0).view(), 0L, nowMs, 1.0d, cur.explicitSeekSeq(),
                            1, 0, 1, 1, "play-consume-head");
                }
                if (cur.playState() == paused) {
                    yield accepted(op, cur, playing, cur.currentMedia(), cur.anchorVideoPosMs(), nowMs,
                            cur.playbackRate(), cur.explicitSeekSeq(), 0, 0, 1, 0, "resume-paused");
                }
                yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "play-unspecified-not-idle-or-paused");
            }
            case RESUME_ONLY -> {
                if (cur.playState() == paused) {
                    yield accepted(op, cur, playing, cur.currentMedia(), cur.anchorVideoPosMs(), nowMs,
                            cur.playbackRate(), cur.explicitSeekSeq(), 0, 0, 1, 0, "resume-paused");
                }
                yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "resume-requires-paused");
            }
            case PAUSE -> {
                if (cur.playState() != playing) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "pause-requires-playing");
                }
                long pos = computedPositionMs(cur, nowMs);
                yield accepted(op, cur, paused, cur.currentMedia(), pos, nowMs, cur.playbackRate(),
                        cur.explicitSeekSeq(), 0, 0, 1, 0, "pause");
            }
            case STOP -> {
                if (cur.playState() == idle) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "stop-on-idle");
                }
                // explicitSeekSeq deliberately maintained within the same timeline.
                yield accepted(op, cur, idle, null, 0L, nowMs, 1.0d, cur.explicitSeekSeq(),
                        0, 0, 1, 0, "stop-preserve-queue");
            }
            case SEEK -> {
                if (cur.playState() != playing && cur.playState() != paused) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "seek-requires-playing-or-paused");
                }
                if (!isKnownDurationSeekableNonLive(cur.currentMedia())) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "seek-unknown-duration-or-live");
                }
                long max = cur.currentMedia().durationSec() * 1000L;
                if (targetVideoPosMs < 0L || targetVideoPosMs > max) {
                    yield rejected(op, cur, TvRejectionCode.OUT_OF_RANGE, "seek-target-out-of-range");
                }
                if (explicitSeekSeq <= cur.explicitSeekSeq()) {
                    yield rejected(op, cur, TvRejectionCode.STALE_STATE_REVISION, "seek-seq-not-monotonic");
                }
                yield accepted(op, cur, cur.playState(), cur.currentMedia(), targetVideoPosMs, nowMs,
                        cur.playbackRate(), explicitSeekSeq, 0, 0, 1, 0, "seek");
            }
            case SET_RATE -> {
                if (cur.playState() != playing && cur.playState() != paused) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "rate-requires-playing-or-paused");
                }
                if (!isKnownDurationSeekableNonLive(cur.currentMedia())) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "rate-unknown-duration-or-live");
                }
                if (!Double.isFinite(rate) || rate < 0.25d || rate > 2.0d) {
                    yield rejected(op, cur, TvRejectionCode.OUT_OF_RANGE, "rate-out-of-range");
                }
                long pos = Math.min(computedPositionMs(cur, nowMs), cur.currentMedia().durationSec() * 1000L);
                yield accepted(op, cur, cur.playState(), cur.currentMedia(), pos, nowMs, rate,
                        cur.explicitSeekSeq(), 0, 0, 1, 0, "set-rate");
            }
            case NEXT -> {
                if (q.isEmpty()) {
                    yield rejected(op, cur, TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, "next-empty-queue");
                }
                yield accepted(op, cur, playing, q.get(0).view(), 0L, nowMs, 1.0d, cur.explicitSeekSeq(),
                        1, 0, 1, 1, "next-consume-head");
            }
            case PREVIOUS -> rejected(op, cur, TvRejectionCode.UNSUPPORTED_COMMAND, "previous-unsupported-wave2a");
            case AUTO_ADVANCE -> {
                if (cur.playState() != playing) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "auto-not-playing");
                }
                if (!isKnownDurationSeekableNonLive(cur.currentMedia())) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "auto-unknown-duration");
                }
                long durMs = cur.currentMedia().durationSec() * 1000L;
                if (computedPositionMs(cur, nowMs) < durMs) {
                    yield rejected(op, cur, TvRejectionCode.INVALID_PLAYBACK_STATE, "auto-not-ended");
                }
                if (q.isEmpty()) {
                    yield accepted(op, cur, idle, null, 0L, nowMs, 1.0d, cur.explicitSeekSeq(),
                            0, 0, 1, 0, "auto-end-to-idle");
                }
                yield accepted(op, cur, playing, q.get(0).view(), 0L, nowMs, 1.0d, cur.explicitSeekSeq(),
                        1, 0, 1, 1, "auto-advance-consume-head");
            }
            case NONE -> rejected(op, cur, TvRejectionCode.UNSUPPORTED_COMMAND, "none-operation");
        };
    }

    /** CAS check in timeline -> state -> queue order. Returns the stale code or null. */
    public static TvRejectionCode casMismatch(ExpectedVersions expected, PlaybackSnapshot cur, boolean checkQueue) {
        if (expected == null || cur == null) {
            return null;
        }
        if (expected.timeline() != null && expected.timeline() != cur.timelineGeneration()) {
            return TvRejectionCode.STALE_TIMELINE_GENERATION;
        }
        if (expected.stateRevision() != null && expected.stateRevision() != cur.stateRevision()) {
            return TvRejectionCode.STALE_STATE_REVISION;
        }
        if (checkQueue && expected.queueRevision() != null && expected.queueRevision() != cur.queueRevision()) {
            return TvRejectionCode.STALE_QUEUE_REVISION;
        }
        return null;
    }

    public static TvAnchor anchorOf(PlaybackSnapshot tv) {
        var origin = new TvFurnitureGeometry.BlockPos(tv.x(), tv.y(), tv.z());
        var cells = TvFurnitureGeometry.footprint(origin, tv.facing(), tv.sizeType(), tv.mountType());
        double sx = 0, sy = 0, sz = 0;
        for (var c : cells) {
            sx += c.x() + 0.5d;
            sy += c.y() + 0.5d;
            sz += c.z() + 0.5d;
        }
        int n = Math.max(1, cells.size());
        return new TvAnchor(tv.world(), sx / n, sy / n, sz / n);
    }

    public static double distanceSquaredToTv(String viewerWorld, double x, double y, double z, PlaybackSnapshot tv) {
        TvAnchor a = anchorOf(tv);
        if (viewerWorld == null || !viewerWorld.equals(a.world())) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = x - a.x(), dy = y - a.y(), dz = z - a.z();
        return dx * dx + dy * dy + dz * dz;
    }

    // ---------------- reads ----------------

    /**
     * Cache-only read (main thread): never performs a synchronous DB read.
     * A cold miss is treated as absent and queues one throttled async refresh
     * on the writer FIFO instead of blocking the caller on the DB.
     */
    public Optional<PlaybackSnapshot> loadSnapshot(String tvId) {
        if (tvId == null) {
            return Optional.empty();
        }
        PlaybackSnapshot cached = snapshotCache.get(tvId);
        if (cached != null) {
            return Optional.of(cached);
        }
        submitAsyncRefresh(tvId);
        return Optional.empty();
    }

    /** Cache-only listing (main thread): never performs a synchronous DB read. */
    public List<PlaybackSnapshot> listActiveSnapshots() {
        if (!cacheWarmed.get()) {
            submitAsyncRefreshAll();
        }
        List<PlaybackSnapshot> out = new ArrayList<>();
        for (PlaybackSnapshot snap : snapshotCache.values()) {
            if ("ACTIVE".equals(snap.state())) {
                out.add(snap);
            }
        }
        return List.copyOf(out);
    }

    /** Cache-only queue read (main thread): never performs a synchronous DB read. */
    public List<QueueItem> loadQueue(String tvId) {
        if (tvId == null) {
            return List.of();
        }
        List<QueueItem> cached = queueCache.get(tvId);
        if (cached != null) {
            return cached;
        }
        submitAsyncRefresh(tvId);
        return List.of();
    }

    private void submitAsyncRefresh(String tvId) {
        if (writer == null || tvId == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = asyncRefreshSubmittedAtMs.put(tvId, now);
        if (prev != null && now - prev < 1_000L) {
            asyncRefreshSubmittedAtMs.put(tvId, prev);
            return;
        }
        try {
            writer.submit((Runnable) () -> {
                TvDatabase db = dbSupplier == null ? null : dbSupplier.get();
                if (db != null) {
                    cacheRefreshQuiet(db, tvId);
                }
            });
        } catch (RuntimeException ignored) {
            // Writer unavailable: the read stays absent (fail-closed, 0ms blocking).
        }
    }

    private void submitAsyncRefreshAll() {
        if (writer == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = asyncRefreshSubmittedAtMs.put("*", now);
        if (prev != null && now - prev < 1_000L) {
            asyncRefreshSubmittedAtMs.put("*", prev);
            return;
        }
        try {
            writer.submit((Runnable) this::refreshCacheFromDb);
        } catch (RuntimeException ignored) {
            // Writer unavailable: the listing stays cache-only (fail-closed).
        }
    }

    /** DRAINING re-check shared by epoch invalidation and mutations (0 DB writes while draining). */
    boolean dispatchAccepting() {
        DispatchGate gate = dispatchGate;
        if (gate == null) {
            return true;
        }
        return gate.canAcceptNewWork(gate.bootInstanceId()) && !gate.mutationsPaused();
    }

    public int queueLength(String tvId) {
        return loadQueue(tvId).size();
    }

    // ---------------- epoch invalidation sink ----------------

    @Override
    public void onInvalidated(TvActorSessionRegistry.InvalidatedEpoch epoch) {
        submitInvalidateEpoch(epoch);
    }

    /**
     * Queues one {@code valid_for_control=0} invalidation on the writer FIFO.
     * Never blocks the caller. The writer task reads the current DB row and
     * applies the invalidation only on a strict match (see
     * {@link #invalidateActorSessionStrict}); unconditional upserts are forbidden.
     */
    public boolean submitInvalidateEpoch(TvActorSessionRegistry.InvalidatedEpoch epoch) {
        if (epoch == null || writer == null || isReadOnly()) {
            return false;
        }
        // DRAINING re-check before queuing: while draining, zero DB writes.
        if (!dispatchAccepting()) {
            return false;
        }
        try {
            writer.submit((Runnable) () -> {
                // Re-check on the writer thread: a drain that began after submission
                // still performs zero DB writes for this invalidation.
                if (!dispatchAccepting()) {
                    return;
                }
                TvDatabase db = dbSupplier.get();
                if (db == null) {
                    return;
                }
                try {
                    invalidateActorSessionStrict(db, epoch);
                } catch (SQLException ignored) {
                    // Writer FIFO is the only store; a failed invalidation write leaves
                    // the in-memory lease revoked, which is the fail-closed side.
                }
            });
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---------------- mutation entry points ----------------

    public CompletableFuture<MutationOutcome> playExplicit(ActorMutationLease lease, String tvId,
            UUID actor, boolean isAdmin, TvSharedMediaView media, ExpectedVersions expected, long nowMs) {
        return playbackCommandInternal(lease, tvId, actor, isAdmin, Operation.PLAY_EXPLICIT, media,
                0L, 1.0d, 0L, expected, false, nowMs);
    }

    public CompletableFuture<MutationOutcome> playbackAction(ActorMutationLease lease, TvPlaybackAction action,
            UUID actor, boolean isAdmin, long nowMs) {
        Operation op = switch (action.command()) {
            case PLAY -> Operation.PLAY_OR_RESUME;
            case PAUSE -> Operation.PAUSE;
            case STOP -> Operation.STOP;
            case SEEK -> Operation.SEEK;
            case SET_RATE -> Operation.SET_RATE;
            case NEXT -> Operation.NEXT;
            case PREVIOUS -> Operation.PREVIOUS;
        };
        // Wire path: timeline+state always; queue additionally for NEXT and for
        // PLAY when it will consume from IDLE (checked dynamically in-tx).
        return playbackCommandInternal(lease, action.tvId(), actor, isAdmin, op, null,
                action.targetVideoPosMs(), action.playbackRate(), action.explicitSeekSeq(),
                ExpectedVersions.of(action.expectedTimelineGeneration(), action.expectedStateRevision(),
                        action.expectedQueueRevision()),
                true, nowMs);
    }

    /** Command path (no wire expected versions: null components adopt the in-tx current values). */
    public CompletableFuture<MutationOutcome> playbackCommand(ActorMutationLease lease, String tvId,
            UUID actor, boolean isAdmin, Operation op, long targetVideoPosMs, double rate,
            long explicitSeekSeq, long nowMs) {
        return playbackCommandInternal(lease, tvId, actor, isAdmin, op, null, targetVideoPosMs, rate,
                explicitSeekSeq, ExpectedVersions.current(), false, nowMs);
    }

    public CompletableFuture<MutationOutcome> enqueue(ActorMutationLease lease, String tvId,
            TvSharedMediaView media, UUID actor, boolean isAdmin, ExpectedVersions expected, long nowMs) {
        return execute(lease, true, tvId, actor, isAdmin, expected, true, nowMs, (db, cur, queue) -> {
            if (actor == null || media == null) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.INVALID_FRAME, "enqueue-actor-media-required");
            }
            if (!TvPlaybackPermissions.canEnqueue(cur, actor, isAdmin)) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "enqueue-permission");
            }
            if (queue.size() >= queueMaxTotal) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, "queue-full-total");
            }
            boolean owner = TvPlaybackPermissions.isOwner(cur, actor);
            if (!owner && !isAdmin) {
                long mine = queue.stream().filter(i -> actor.toString().equals(i.addedByUuid())).count();
                if (mine >= queueMaxPerNonOwner) {
                    throw new TvLinearizer.BusinessReject(TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, "queue-full-per-nonowner");
                }
            }
            Decision d = new Decision(true, null, Operation.NONE, cur.playState(), cur.currentMedia(),
                    cur.anchorVideoPosMs(), cur.anchorServerEpochMs(), cur.playbackRate(), cur.explicitSeekSeq(),
                    0, 0, 0, 1, "enqueue");
            long seq = queue.stream().mapToLong(QueueItem::seq).max().orElse(0L) + 1L;
            return new TxOutcome(d, null, (db2, c2, q2) -> insertQueueItem(db2, tvId, seq, media, actor.toString(), nowMs));
        });
    }

    public CompletableFuture<MutationOutcome> removeAt(ActorMutationLease lease, String tvId, int index,
            UUID actor, boolean isAdmin, ExpectedVersions expected, long nowMs) {
        return execute(lease, true, tvId, actor, isAdmin, expected, true, nowMs, (db, cur, queue) -> {
            if (index < 0 || index >= queue.size()) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, "remove-out-of-range");
            }
            QueueItem entry = queue.get(index);
            boolean alreadyPlayed = cur.currentMedia() != null && entry.view() != null
                    && entry.view().equals(cur.currentMedia());
            if (!TvPlaybackPermissions.canRemoveAt(cur, actor, isAdmin, entry.addedByUuid(), alreadyPlayed)) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "remove-permission");
            }
            Decision d = new Decision(true, null, Operation.NONE, cur.playState(), cur.currentMedia(),
                    cur.anchorVideoPosMs(), cur.anchorServerEpochMs(), cur.playbackRate(), cur.explicitSeekSeq(),
                    0, 0, 0, 1, "remove-at");
            return new TxOutcome(d, null, (db2, c2, q2) ->
                    db2.execute("DELETE FROM tv_queue_items WHERE tv_id=? AND seq=?", tvId, entry.seq()));
        });
    }

    public CompletableFuture<MutationOutcome> clearQueue(ActorMutationLease lease, String tvId,
            UUID actor, boolean isAdmin, ExpectedVersions expected, long nowMs) {
        return execute(lease, true, tvId, actor, isAdmin, expected, true, nowMs, (db, cur, queue) -> {
            if (!TvPlaybackPermissions.canClear(cur, actor, isAdmin)) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "clear-permission");
            }
            // Clearing an already-empty queue succeeds when the expected queue
            // revision CAS matched (checked before this work): all rows deleted
            // (none) and queue_revision advances by one, like any other clear.
            Decision d = new Decision(true, null, Operation.NONE, cur.playState(), cur.currentMedia(),
                    cur.anchorVideoPosMs(), cur.anchorServerEpochMs(), cur.playbackRate(), cur.explicitSeekSeq(),
                    0, 0, 0, 1, "queue-clear");
            return new TxOutcome(d, null, (db2, c2, q2) ->
                    db2.execute("DELETE FROM tv_queue_items WHERE tv_id=?", tvId));
        });
    }

    /** @param actor null only for the console path (caller already performed the console check). */
    public CompletableFuture<MutationOutcome> setPermissionMode(ActorMutationLease lease, String tvId,
            TvStateAnchorFrame.PermissionMode newMode, UUID actor, boolean isAdmin,
            ExpectedVersions expected, long nowMs) {
        boolean leaseRequired = lease != null;
        return execute(lease, leaseRequired, tvId, actor, isAdmin, expected, false, nowMs, (db, cur, queue) -> {
            if (newMode == null) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.INVALID_FRAME, "mode-required");
            }
            if (!TvPlaybackPermissions.canSetPermissionMode(cur, actor, isAdmin)) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "mode-permission");
            }
            Decision d = new Decision(true, null, Operation.NONE, cur.playState(), cur.currentMedia(),
                    cur.anchorVideoPosMs(), cur.anchorServerEpochMs(), cur.playbackRate(), cur.explicitSeekSeq(),
                    0, 0, 1, 0, "set-permission-mode");
            return new TxOutcome(d, newMode.name(), null);
        });
    }

    /** Trigger 13: server-side known-duration end-of-media advance. No actor lease. */
    public CompletableFuture<MutationOutcome> autoAdvance(String tvId, long nowMs) {
        return execute(null, false, tvId, null, false, ExpectedVersions.current(), false, nowMs, (db, cur, queue) -> {
            Decision d = decide(Operation.AUTO_ADVANCE, cur, queue, null, 0L, 1.0d, cur.explicitSeekSeq(), nowMs);
            if (!d.accepted()) {
                throw new TvLinearizer.BusinessReject(d.rejection(), d.detail());
            }
            QueueChange change = d.consumeCount() > 0
                    ? (db2, c2, q2) -> deleteHead(db2, tvId, q2) : null;
            return new TxOutcome(d, null, change);
        });
    }

    /** Trigger 1: normal restart resets every ACTIVE TV to IDLE (queue preserved). */
    public CompletableFuture<Boolean> resetActiveForNormalRestart(long nowMs) {
        CompletableFuture<Boolean> cf = new CompletableFuture<>();
        if (writer == null || isReadOnly()) {
            cf.complete(false);
            return cf;
        }
        try {
            writer.submit((Runnable) () -> {
                try {
                    TvDatabase db = dbSupplier.get();
                    if (db == null) {
                        cf.complete(false);
                        return;
                    }
                    db.execute("UPDATE tv_installations SET play_state='IDLE', current_media_json=NULL, "
                            + "anchor_video_pos_ms=0, anchor_server_epoch_ms=?, playback_rate=1.0, explicit_seek_seq=0, "
                            + "timeline_generation=timeline_generation+1, state_revision=state_revision+1, "
                            + "row_version=row_version+1, updated_at_ms=? WHERE state='ACTIVE'", nowMs, nowMs);
                    // Same writer thread: republish every snapshot/queue to the
                    // main-thread cache before signalling completion.
                    refreshCacheFromDb();
                    cf.complete(true);
                } catch (Exception e) {
                    cf.complete(false);
                }
            });
        } catch (RuntimeException e) {
            cf.complete(false);
        }
        return cf;
    }

    private CompletableFuture<MutationOutcome> playbackCommandInternal(ActorMutationLease lease, String tvId,
            UUID actor, boolean isAdmin, Operation op, TvSharedMediaView explicitMedia,
            long targetVideoPosMs, double rate, long explicitSeekSeq, ExpectedVersions expected,
            boolean wireQueueCas, long nowMs) {
        return execute(lease, true, tvId, actor, isAdmin, expected, false, nowMs, (db, cur, queue) -> {
            if (!TvPlaybackPermissions.canOperatePlayback(cur, actor, isAdmin)) {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "playback-permission");
            }
            if (wireQueueCas && expected != null && expected.queueRevision() != null) {
                boolean queueCasApplies = op == Operation.NEXT
                        || (op == Operation.PLAY_OR_RESUME && cur.playState() == TvStateAnchorFrame.PlayState.IDLE);
                if (queueCasApplies && expected.queueRevision() != cur.queueRevision()) {
                    throw new TvLinearizer.BusinessReject(TvRejectionCode.STALE_QUEUE_REVISION, "queue-cas");
                }
            }
            Decision d = decide(op, cur, queue, explicitMedia, targetVideoPosMs, rate, explicitSeekSeq, nowMs);
            if (!d.accepted()) {
                throw new TvLinearizer.BusinessReject(d.rejection(), d.detail());
            }
            QueueChange change = d.consumeCount() > 0
                    ? (db2, c2, q2) -> deleteHead(db2, tvId, q2) : null;
            return new TxOutcome(d, null, change);
        });
    }

    // ---------------- transaction template ----------------

    @FunctionalInterface
    private interface QueueChange {
        void apply(TvDatabase db, PlaybackSnapshot cur, List<QueueItem> queue) throws Exception;
    }

    private record TxOutcome(Decision decision, String newPermissionMode, QueueChange queueChange) {}

    @FunctionalInterface
    private interface TxWork {
        TxOutcome apply(TvDatabase db, PlaybackSnapshot cur, List<QueueItem> queue) throws Exception;
    }

    private CompletableFuture<MutationOutcome> execute(ActorMutationLease lease, boolean leaseRequired,
            String tvId, UUID actor, boolean isAdmin, ExpectedVersions expected, boolean checkQueueCas,
            long nowMs, TxWork work) {
        CompletableFuture<MutationOutcome> cf = new CompletableFuture<>();
        if (writer == null || tvId == null) {
            cf.complete(MutationOutcome.rejected(TvRejectionCode.INVALID_FRAME,
                    Linearization.REJECTED_BEFORE_TX, "writer-or-tv-missing", null));
            return cf;
        }
        // One operation id per execution, recorded in tv_playback_op_log inside
        // the mutation transaction; commit-unknown readback keys on it alone.
        String opId = UUID.randomUUID().toString();
        try {
            writer.submit((Runnable) () -> {
                try {
                    cf.complete(executeOnWriter(lease, leaseRequired, tvId, actor, isAdmin, expected,
                            checkQueueCas, opId, nowMs, work));
                } catch (Throwable t) {
                    // A writer fault escaping executeOnWriter is commit-unknown by
                    // definition: quarantine the TV until a readback can resolve it.
                    putUnknownCommit(tvId, opId);
                    snapshotCache.remove(tvId);
                    queueCache.remove(tvId);
                    cf.complete(new MutationOutcome(false, false, null, Linearization.COMMIT_UNKNOWN, true,
                            "writer-fault:" + t.getClass().getSimpleName(), null, 0));
                }
            });
        } catch (RuntimeException e) {
            cf.complete(MutationOutcome.rejected(TvRejectionCode.INVALID_FRAME,
                    Linearization.REJECTED_BEFORE_TX, "writer-rejected", null));
        }
        return cf;
    }

    enum UnknownResolution { NONE, CONFIRMED_COMMITTED, CONFIRMED_NOT_COMMITTED, UNRESOLVED }

    /**
     * Writer-thread readback for a quarantined COMMIT_UNKNOWN outcome. The
     * operation id is inserted into {@code tv_playback_op_log} in the same
     * transaction as the mutation itself, so on the single writer connection
     * the log row is present iff that transaction committed: an op-id match
     * is the only proof of a commit, and its absence (read back on the writer
     * thread after the transaction finished) proves no commit. row_version
     * is never consulted for this decision.
     */
    UnknownResolution resolveUnknownCommit(TvDatabase db, String tvId, boolean fireListener) {
        UnknownCommit pending = unknownCommits.get(tvId);
        if (pending == null) {
            return UnknownResolution.NONE;
        }
        if (pending.opId() == null || pending.opId().isBlank()) {
            return UnknownResolution.UNRESOLVED;
        }
        boolean recorded;
        try {
            recorded = db.hasPlaybackOpRecord(pending.opId());
        } catch (SQLException | RuntimeException e) {
            return UnknownResolution.UNRESOLVED;
        }
        unknownCommits.remove(tvId);
        if (!recorded) {
            return UnknownResolution.CONFIRMED_NOT_COMMITTED;
        }
        if (fireListener) {
            // A later operation triggered resolution: subscribers must receive
            // the confirmed snapshot synchronously (listener hops to main).
            unknownCommitConfirmedListener.accept(tvId);
        }
        return UnknownResolution.CONFIRMED_COMMITTED;
    }

    private MutationOutcome executeOnWriter(ActorMutationLease lease, boolean leaseRequired, String tvId,
            UUID actor, boolean isAdmin, ExpectedVersions expected, boolean checkQueueCas, String opId,
            long nowMs, TxWork txWork) {
        TvDatabase db = dbSupplier == null ? null : dbSupplier.get();
        if (db == null) {
            return MutationOutcome.rejected(TvRejectionCode.INVALID_FRAME,
                    Linearization.REJECTED_BEFORE_TX, "db-unavailable", null);
        }
        // DRAINING gate: once draining (or mutations paused) no new mutation is
        // admitted — rejected before BEGIN with zero DB writes.
        if (!dispatchAccepting()) {
            return MutationOutcome.rejected(TvRejectionCode.INVALID_PLAYBACK_STATE,
                    Linearization.REJECTED_BEFORE_TX, "draining", loadSnapshotQuiet(db, tvId));
        }
        // Quarantine: a previous COMMIT_UNKNOWN for this TV must be resolved by
        // readback before any later operation may write.
        if (unknownCommits.containsKey(tvId)) {
            UnknownResolution resolution = resolveUnknownCommit(db, tvId, true);
            if (resolution == UnknownResolution.UNRESOLVED) {
                snapshotCache.remove(tvId);
                queueCache.remove(tvId);
                return new MutationOutcome(false, false, null, Linearization.COMMIT_UNKNOWN, true,
                        "commit-unknown-quarantined", null, 0);
            }
            cacheRefreshQuiet(db, tvId);
        }
        if (isReadOnly()) {
            return MutationOutcome.rejected(TvRejectionCode.INVALID_PLAYBACK_STATE,
                    Linearization.READONLY_REJECTED, "readonly_restart_check", loadSnapshotQuiet(db, tvId));
        }
        AtomicReference<TxOutcome> holder = new AtomicReference<>();
        AtomicReference<PlaybackSnapshot> beforeHolder = new AtomicReference<>();
        TvLinearizer.Tx<TxOutcome> tx = new TvLinearizer.Tx<>() {
            @Override
            public void begin() throws Exception {
                db.execute("BEGIN IMMEDIATE");
            }

            @Override
            public TxOutcome work() throws Exception {
                PlaybackSnapshot cur = loadSnapshotDb(db, tvId);
                beforeHolder.set(cur);
                if (cur == null || !"ACTIVE".equals(cur.state())) {
                    throw new TvLinearizer.BusinessReject(TvRejectionCode.TV_NOT_ACTIVE, "tv-not-active");
                }
                TvRejectionCode cas = casMismatch(expected, cur, checkQueueCas);
                if (cas != null) {
                    throw new TvLinearizer.BusinessReject(cas, "cas-mismatch");
                }
                List<QueueItem> queue = loadQueueDb(db, tvId);
                TxOutcome outcome = txWork.apply(db, cur, queue);
                Decision d = outcome.decision();
                String mode = outcome.newPermissionMode() != null
                        ? outcome.newPermissionMode() : cur.permissionMode().name();
                int updated = db.execute(
                        "UPDATE tv_installations SET play_state=?, current_media_json=?, anchor_video_pos_ms=?, "
                                + "anchor_server_epoch_ms=?, playback_rate=?, explicit_seek_seq=?, permission_mode=?, "
                                + "timeline_generation=timeline_generation+?, state_revision=state_revision+?, "
                                + "queue_revision=queue_revision+?, row_version=row_version+1, updated_at_ms=? "
                                + "WHERE tv_id=? AND state='ACTIVE' AND timeline_generation=? AND state_revision=? "
                                + "AND queue_revision=? AND row_version=?",
                        d.newPlayState().name(), mediaToJson(d.newMedia()), d.anchorVideoPosMs(),
                        d.anchorServerEpochMs(), d.playbackRate(), d.explicitSeekSeqAfter(), mode,
                        d.timelineDelta(), d.stateDelta(), d.queueDelta(), nowMs, tvId,
                        cur.timelineGeneration(), cur.stateRevision(), cur.queueRevision(), cur.rowVersion());
                if (updated != 1) {
                    throw new TvLinearizer.BusinessReject(TvRejectionCode.STALE_STATE_REVISION, "conditional-update-0");
                }
                if (outcome.queueChange() != null) {
                    outcome.queueChange().apply(db, cur, queue);
                }
                if (lease != null) {
                    upsertActorSession(db, lease.actorUuid.toString(), lease.connectionId,
                            lease.subscriptionGeneration, lease.targetTvId, lease.controlEpoch,
                            lease.targetTvId, false, 1, nowMs);
                }
                // Same transaction as the mutation: commit-unknown readback can
                // therefore key solely on this operation id.
                db.recordPlaybackOp(opId, tvId, nowMs);
                holder.set(outcome);
                return outcome;
            }

            @Override
            public void commit() throws Exception {
                db.execute("COMMIT");
            }

            @Override
            public void rollback() {
                try {
                    db.execute("ROLLBACK");
                } catch (SQLException e) {
                    // Never swallow: TvLinearizer classifies a throwing rollback
                    // as COMMIT_UNKNOWN (case C quarantine), not a certain outcome.
                    throw new RuntimeException("rollback failed", e);
                }
            }
        };
        TvLinearizer.Result<TxOutcome> result = TvLinearizer.run(lease, leaseRequired, tx, afterSecondLeaseCheckHook);
        return switch (result.kind()) {
            case COMMITTED -> {
                PlaybackSnapshot afterCommit = loadSnapshotQuiet(db, tvId);
                cacheRefreshQuiet(db, tvId);
                // Playback already committed: best-effort history recording on
                // this writer thread, outside the committed transaction.
                recordPublicHistoryQuiet(db, beforeHolder.get(), afterCommit, nowMs);
                yield new MutationOutcome(true, true, null, Linearization.COMMITTED,
                        result.leaseInvalidatedAfterCommit(), result.detail(),
                        afterCommit, result.value() == null ? 0 : result.value().decision().consumeCount());
            }
            case INVALIDATED_BEFORE -> {
                cacheRefreshQuiet(db, tvId);
                yield MutationOutcome.rejected(TvRejectionCode.ACTOR_SESSION_INVALIDATED,
                        Linearization.INVALIDATED_BEFORE_LINEARIZATION, result.detail(), loadSnapshotQuiet(db, tvId));
            }
            case BUSINESS_REJECTED -> {
                cacheRefreshQuiet(db, tvId);
                yield MutationOutcome.rejected(result.rejection(),
                        Linearization.REJECTED_BEFORE_TX, result.detail(), loadSnapshotQuiet(db, tvId));
            }
            case COMMIT_UNKNOWN -> resolveCommitUnknown(db, tvId, opId, holder.get(), result.detail(),
                    beforeHolder.get(), nowMs);
        };
    }

    /**
     * Case C handling: quarantine the TV, then immediately read back the row on
     * this writer thread. A confirmed commit is reported as committed (the
     * caller broadcasts to subscribers but suppresses the individual reply); a
     * confirmed non-commit releases the quarantine with the unknown outcome
     * preserved for the original caller; anything else stays quarantined until
     * a later operation's readback resolves it.
     */
    private MutationOutcome resolveCommitUnknown(TvDatabase db, String tvId, String opId,
            TxOutcome holderOutcome, String detail, PlaybackSnapshot beforeCommit, long nowMs) {
        putUnknownCommit(tvId, opId);
        UnknownResolution resolution = resolveUnknownCommit(db, tvId, false);
        return switch (resolution) {
            case CONFIRMED_COMMITTED -> {
                cacheRefreshQuiet(db, tvId);
                PlaybackSnapshot afterCommit = loadSnapshotQuiet(db, tvId);
                // Readback proved the commit: same best-effort recording as the
                // plain committed path (still after the fact, never rolled back).
                recordPublicHistoryQuiet(db, beforeCommit, afterCommit, nowMs);
                int consumed = holderOutcome == null ? 0 : holderOutcome.decision().consumeCount();
                yield new MutationOutcome(true, true, null, Linearization.COMMITTED, true,
                        "commit-unknown-readback-committed:" + detail,
                        afterCommit, consumed);
            }
            case CONFIRMED_NOT_COMMITTED -> {
                cacheRefreshQuiet(db, tvId);
                yield new MutationOutcome(false, false, null, Linearization.COMMIT_UNKNOWN, true,
                        detail + ":readback-not-committed", loadSnapshotQuiet(db, tvId), 0);
            }
            default -> {
                snapshotCache.remove(tvId);
                queueCache.remove(tvId);
                yield new MutationOutcome(false, false, null, Linearization.COMMIT_UNKNOWN, true,
                        detail, null, 0);
            }
        };
    }

    /**
     * Best-effort shared public-history recording for one committed mutation
     * (B-234b-2). Runs on the writer thread strictly after the playback
     * transaction committed, so a failure here can never roll back or fail the
     * playback. Records only playback-start transitions: the after snapshot is
     * {@code PLAYING} and either the before state was not {@code PLAYING}
     * (play/resume) or the media switched (next/auto-advance) — seek, rate,
     * pause, stop and rejected operations never reach this (or fail the gate).
     */
    private void recordPublicHistoryQuiet(TvDatabase db, PlaybackSnapshot before, PlaybackSnapshot after,
            long nowMs) {
        try {
            TvPublicHistoryStore store = publicHistoryStore;
            Supplier<TvPluginConfig> configSupplier = publicHistoryConfigSupplier;
            BooleanSupplier verifyCompiledSupplier = publicHistoryVerifyCompiledSupplier;
            if (db == null || before == null || after == null
                    || store == null || configSupplier == null || verifyCompiledSupplier == null) {
                return;
            }
            if (after.playState() != TvStateAnchorFrame.PlayState.PLAYING || after.currentMedia() == null) {
                return;
            }
            TvSharedMediaView beforeMedia = before.currentMedia();
            boolean mediaSwitched = beforeMedia == null
                    || beforeMedia.serviceCandidate() != after.currentMedia().serviceCandidate()
                    || !Objects.equals(beforeMedia.normalizedId(), after.currentMedia().normalizedId());
            if (before.playState() == TvStateAnchorFrame.PlayState.PLAYING && !mediaSwitched) {
                return;
            }
            TvPluginConfig config = configSupplier.get();
            if (config == null
                    || !config.effectiveEnabled(TvPluginConfig.Feature.PUBLIC_HISTORY,
                            verifyCompiledSupplier.getAsBoolean())) {
                return;
            }
            // Eligibility (VERIFIED_PUBLIC && !liveHint) is rechecked by the store.
            store.record(db, after.currentMedia(), nowMs,
                    config.publicHistoryMaxEntries(), config.publicHistoryRetentionDays());
        } catch (Throwable ignored) {
            // History is best-effort: the committed playback stands regardless.
        }
    }

    private PlaybackSnapshot loadSnapshotQuiet(TvDatabase db, String tvId) {
        try {
            return loadSnapshotDb(db, tvId);
        } catch (Throwable e) {
            return null;
        }
    }

    // ---------------- DB helpers ----------------

    private static PlaybackSnapshot loadSnapshotDb(TvDatabase db, String tvId) throws SQLException {
        var rows = db.query("SELECT * FROM tv_installations WHERE tv_id=?", tvId);
        return rows.isEmpty() ? null : mapSnapshot(rows.get(0));
    }

    private static List<QueueItem> loadQueueDb(TvDatabase db, String tvId) throws SQLException {
        List<QueueItem> out = new ArrayList<>();
        for (var row : db.query("SELECT * FROM tv_queue_items WHERE tv_id=? ORDER BY seq ASC", tvId)) {
            out.add(new QueueItem(lng(row, "seq"), queueViewFromRow(row),
                    str(row, "added_by_uuid"), lng(row, "added_at_ms")));
        }
        return List.copyOf(out);
    }

    private static void deleteHead(TvDatabase db, String tvId, List<QueueItem> queue) throws SQLException {
        if (queue == null || queue.isEmpty()) {
            return;
        }
        db.execute("DELETE FROM tv_queue_items WHERE tv_id=? AND seq=?", tvId, queue.get(0).seq());
    }

    private static void insertQueueItem(TvDatabase db, String tvId, long seq, TvSharedMediaView view,
            String addedByUuid, long nowMs) throws SQLException {
        db.execute("INSERT INTO tv_queue_items(tv_id,seq,service_candidate,normalized_id,live_hint,title,"
                        + "duration_sec,thumbnail_url,access_status,seekability,added_by_uuid,added_at_ms) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                tvId, seq, view.serviceCandidate().name(), view.normalizedId(), view.liveHint() ? 1 : 0,
                view.title() == null ? "" : view.title(), view.durationSec(),
                view.thumbnailUrlOrEmpty() == null ? "" : view.thumbnailUrlOrEmpty(),
                view.accessStatus().name(), view.seekability().name(), addedByUuid, nowMs);
    }

    /**
     * Strict in-transaction actor-session write (valid=1 path): reads the current
     * DB row first and compares the full tuple (connection / subscription
     * generation / target TV / control epoch).
     *
     * <ul>
     *   <li>Absent row: inserted (conditional on the read).</li>
     *   <li>Invalidated row ({@code valid_for_control=0}, e.g. quit/rejoin of the
     *       old connection): taken over by the new active lease — the UPDATE
     *       rewrites the connection id and republishes {@code valid=1}.</li>
     *   <li>Valid row with any tuple mismatch: business rejection
     *       {@code ACTOR_SESSION_INVALIDATED}; the caller transaction rolls
     *       back as a whole, so a stale lease can never resurrect or overwrite
     *       another session (silent return is forbidden).</li>
     * </ul>
     */
    static void upsertActorSession(TvDatabase db, String actorUuid, String connectionId, long subscriptionGeneration,
            String activeTvId, long controlEpoch, String targetTvId, boolean watchAlong, int validForControl,
            long nowMs) throws SQLException, TvLinearizer.BusinessReject {
        var rows = db.query("SELECT connection_id, subscription_generation, control_epoch, target_tv_id, "
                        + "valid_for_control FROM tv_actor_sessions WHERE actor_uuid=?",
                actorUuid);
        if (rows.isEmpty()) {
            db.execute("INSERT INTO tv_actor_sessions(actor_uuid,connection_id,subscription_generation,control_epoch,"
                            + "active_tv_id,target_tv_id,watch_along,valid_for_control,updated_at_ms) "
                            + "VALUES(?,?,?,?,?,?,?,?,?)",
                    actorUuid, connectionId, subscriptionGeneration, controlEpoch, activeTvId, targetTvId,
                    watchAlong ? 1 : 0, validForControl, nowMs);
            return;
        }
        var row = rows.get(0);
        boolean persistedValid = lng(row, "valid_for_control") != 0L;
        if (!persistedValid) {
            // Takeover: the previous connection/lease was invalidated (quit,
            // death, replacement). The registry-active lease republishes its
            // full connection tuple; epoch numbering restarts per connection,
            // so no cross-connection epoch comparison applies here.
            db.execute("UPDATE tv_actor_sessions SET connection_id=?, subscription_generation=?, control_epoch=?, "
                            + "active_tv_id=?, target_tv_id=?, watch_along=?, valid_for_control=?, updated_at_ms=? "
                            + "WHERE actor_uuid=?",
                    connectionId, subscriptionGeneration, controlEpoch, activeTvId, targetTvId,
                    watchAlong ? 1 : 0, validForControl, nowMs, actorUuid);
            return;
        }
        boolean tupleMatches = Objects.equals(connectionId, str(row, "connection_id"))
                && subscriptionGeneration == lng(row, "subscription_generation")
                && Objects.equals(targetTvId, str(row, "target_tv_id"))
                && controlEpoch == lng(row, "control_epoch");
        if (!tupleMatches) {
            throw new TvLinearizer.BusinessReject(TvRejectionCode.ACTOR_SESSION_INVALIDATED,
                    "actor-session-tuple-mismatch");
        }
        db.execute("UPDATE tv_actor_sessions SET connection_id=?, subscription_generation=?, control_epoch=?, "
                        + "active_tv_id=?, target_tv_id=?, watch_along=?, valid_for_control=?, updated_at_ms=? "
                        + "WHERE actor_uuid=?",
                connectionId, subscriptionGeneration, controlEpoch, activeTvId, targetTvId,
                watchAlong ? 1 : 0, validForControl, nowMs, actorUuid);
    }

    /**
     * Strict writer-side epoch invalidation: reads the current DB row and flips
     * {@code valid_for_control=0} only when connection, target TV and epoch order
     * all match the invalidated lease. An absent row is inserted as already
     * invalidated (conditional on the read); a superseded/newer row is untouched.
     *
     * @return true when the invalidation was applied
     */
    static boolean invalidateActorSessionStrict(TvDatabase db,
            TvActorSessionRegistry.InvalidatedEpoch epoch) throws SQLException {
        var rows = db.query("SELECT connection_id, subscription_generation, control_epoch, target_tv_id "
                + "FROM tv_actor_sessions WHERE actor_uuid=?", epoch.actorUuid().toString());
        if (rows.isEmpty()) {
            db.execute("INSERT INTO tv_actor_sessions(actor_uuid,connection_id,subscription_generation,control_epoch,"
                            + "active_tv_id,target_tv_id,watch_along,valid_for_control,updated_at_ms) "
                            + "VALUES(?,?,?,?,?,?,?,?,?)",
                    epoch.actorUuid().toString(), epoch.connectionId(), epoch.subscriptionGeneration(),
                    epoch.newControlEpoch(), epoch.targetTvId(), epoch.targetTvId(),
                    epoch.watchAlong() ? 1 : 0, 0, epoch.atMs());
            return true;
        }
        var row = rows.get(0);
        // Full-tuple match, same tuple as the valid=1 upsert path: connection,
        // subscription generation and target TV must all equal the persisted
        // row, and the invalidation epoch must advance the persisted epoch.
        if (!Objects.equals(epoch.connectionId(), str(row, "connection_id"))) {
            return false;
        }
        if (epoch.subscriptionGeneration() != lng(row, "subscription_generation")) {
            return false;
        }
        if (epoch.newControlEpoch() <= lng(row, "control_epoch")) {
            return false;
        }
        if (!Objects.equals(epoch.targetTvId(), str(row, "target_tv_id"))) {
            return false;
        }
        db.execute("UPDATE tv_actor_sessions SET valid_for_control=0, control_epoch=?, updated_at_ms=? "
                + "WHERE actor_uuid=?", epoch.newControlEpoch(), epoch.atMs(), epoch.actorUuid().toString());
        return true;
    }

    private static PlaybackSnapshot mapSnapshot(Map<String, Object> row) {
        return new PlaybackSnapshot(
                str(row, "tv_id"), str(row, "owner_uuid"), str(row, "owner_name"),
                str(row, "world"), str(row, "world_uuid"),
                (int) lng(row, "x"), (int) lng(row, "y"), (int) lng(row, "z"),
                TvFacing.valueOf(str(row, "facing")), TvSizeType.valueOf(str(row, "size_type")),
                TvMountType.valueOf(str(row, "mount_type")),
                TvStateAnchorFrame.PermissionMode.valueOf(str(row, "permission_mode")),
                TvStateAnchorFrame.PlayState.valueOf(str(row, "play_state")),
                mediaFromJson(str(row, "current_media_json")),
                lng(row, "anchor_video_pos_ms"), lng(row, "anchor_server_epoch_ms"),
                dbl(row, "playback_rate"), lng(row, "explicit_seek_seq"),
                lng(row, "timeline_generation"), lng(row, "state_revision"), lng(row, "queue_revision"),
                lng(row, "row_version"), str(row, "state"));
    }

    public static String mediaToJson(TvSharedMediaView view) {
        if (view == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("normalizedId", view.normalizedId());
        map.put("serviceCandidate", view.serviceCandidate().name());
        map.put("title", view.title() == null ? "" : view.title());
        map.put("durationSec", view.durationSec());
        map.put("thumbnailUrlOrEmpty", view.thumbnailUrlOrEmpty() == null ? "" : view.thumbnailUrlOrEmpty());
        map.put("accessStatus", view.accessStatus().name());
        map.put("seekability", view.seekability().name());
        map.put("liveHint", view.liveHint());
        return TvStrictJson.write(map);
    }

    public static TvSharedMediaView mediaFromJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> map = TvStrictJson.parseObject(json);
            return new TvSharedMediaView(
                    TvStrictJson.requireString(map, "normalizedId"),
                    TvMediaReference.ServiceCandidate.valueOf(TvStrictJson.requireString(map, "serviceCandidate")),
                    TvStrictJson.requireString(map, "title"),
                    TvStrictJson.requireLong(map, "durationSec"),
                    TvStrictJson.requireString(map, "thumbnailUrlOrEmpty"),
                    TvMediaReference.AccessStatus.valueOf(TvStrictJson.requireString(map, "accessStatus")),
                    TvMediaReference.Seekability.valueOf(TvStrictJson.requireString(map, "seekability")),
                    TvStrictJson.requireBoolean(map, "liveHint"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static TvSharedMediaView queueViewFromRow(Map<String, Object> row) {
        try {
            return new TvSharedMediaView(
                    str(row, "normalized_id"),
                    TvMediaReference.ServiceCandidate.valueOf(str(row, "service_candidate")),
                    str(row, "title"),
                    lng(row, "duration_sec"),
                    str(row, "thumbnail_url"),
                    TvMediaReference.AccessStatus.valueOf(str(row, "access_status")),
                    TvMediaReference.Seekability.valueOf(str(row, "seekability")),
                    lng(row, "live_hint") != 0L);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String str(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v == null ? "" : String.valueOf(v);
    }

    private static long lng(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static double dbl(Map<String, Object> row, String col) {
        Object v = row == null ? null : row.get(col);
        return v instanceof Number n ? n.doubleValue() : 0.0d;
    }
}
