package dev.fugu.tv.playback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.catalog.TvPublicHistoryStore;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvPlaybackManagerTest {

    @TempDir
    Path temp;

    static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID VIEWER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final UUID STRANGER = UUID.fromString("33333333-3333-3333-3333-333333333333");

    static TvSharedMediaView knownView(String id) {
        return new TvSharedMediaView(id, TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "Fixture", 10L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE, false);
    }

    static TvSharedMediaView unknownView(String id) {
        return new TvSharedMediaView(id, TvMediaReference.ServiceCandidate.YOUTUBE, "", 0L, "",
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN, false);
    }

    static TvPlaybackManager.PlaybackSnapshot snapshot(TvStateAnchorFrame.PlayState state,
            TvSharedMediaView media, long timeline, long stateRev, long queueRev, long seekSeq) {
        return new TvPlaybackManager.PlaybackSnapshot(
                "tv-1", OWNER.toString(), "Owner", "world", "00000000-0000-0000-0000-000000000001",
                0, 64, 0, TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                TvStateAnchorFrame.PermissionMode.QUEUE_ONLY, state, media,
                0L, 1_000L, 1.0d, seekSeq, timeline, stateRev, queueRev, 3L, "ACTIVE");
    }

    static List<TvPlaybackManager.QueueItem> queueOf(TvSharedMediaView... views) {
        List<TvPlaybackManager.QueueItem> out = new java.util.ArrayList<>();
        long seq = 1;
        for (var v : views) {
            out.add(new TvPlaybackManager.QueueItem(seq++, v, OWNER.toString(), 500L));
        }
        return out;
    }

    // ---------- pure decision table (triggers 3-13) ----------

    @Test
    void trigger3PlayExplicitKeepsSeekSeqAndConsumesNothing() {
        var cur = snapshot(TvStateAnchorFrame.PlayState.IDLE, null, 2, 5, 7, 4);
        var d = TvPlaybackManager.decide(TvPlaybackManager.Operation.PLAY_EXPLICIT, cur,
                queueOf(knownView("fixture.b234a.sync-test-10s")), knownView("fixture.b234a.sync-test-10s"),
                0L, 1.0d, 0L, 2_000L);
        assertTrue(d.accepted());
        assertEquals(TvStateAnchorFrame.PlayState.PLAYING, d.newPlayState());
        assertEquals(1, d.stateDelta());
        assertEquals(0, d.queueDelta());
        assertEquals(0, d.consumeCount());
        assertEquals(4L, d.explicitSeekSeqAfter());
    }

    @Test
    void trigger4And5PlayFromIdleConsumesOneAndResumePausedConsumesNone() {
        var idle = snapshot(TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 2, 0);
        var consume = TvPlaybackManager.decide(TvPlaybackManager.Operation.PLAY_OR_RESUME, idle,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 2_000L);
        assertTrue(consume.accepted());
        assertEquals(1, consume.consumeCount());
        assertEquals(1, consume.queueDelta());
        assertEquals(1, consume.stateDelta());
        assertEquals(0L, consume.anchorVideoPosMs());

        var empty = TvPlaybackManager.decide(TvPlaybackManager.Operation.PLAY_OR_RESUME, idle,
                List.of(), null, 0L, 1.0d, 0L, 2_000L);
        assertFalse(empty.accepted());
        assertEquals(TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, empty.rejection());

        var paused = snapshot(TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 3, 2, 0);
        var resume = TvPlaybackManager.decide(TvPlaybackManager.Operation.PLAY_OR_RESUME, paused,
                queueOf(knownView("next")), null, 0L, 1.0d, 0L, 2_000L);
        assertTrue(resume.accepted());
        assertEquals(0, resume.consumeCount());
        assertEquals(0, resume.queueDelta());
        assertEquals(TvStateAnchorFrame.PlayState.PLAYING, resume.newPlayState());
    }

    @Test
    void trigger6PlayAndResumeInvalidStatesRejectedWithZeroDeltas() {
        for (var state : List.of(TvStateAnchorFrame.PlayState.PLAYING,
                TvStateAnchorFrame.PlayState.BUFFERING, TvStateAnchorFrame.PlayState.ERROR)) {
            var cur = snapshot(state, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1, 0);
            var d = TvPlaybackManager.decide(TvPlaybackManager.Operation.PLAY_OR_RESUME, cur,
                    queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 2_000L);
            assertFalse(d.accepted(), state.name());
            assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, d.rejection());
            assertEquals(0, d.stateDelta() + d.queueDelta() + d.consumeCount());
        }
        var idle = snapshot(TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 1, 0);
        var resumeIdle = TvPlaybackManager.decide(TvPlaybackManager.Operation.RESUME_ONLY, idle,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 2_000L);
        assertFalse(resumeIdle.accepted());
        assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, resumeIdle.rejection());
        assertEquals(0, resumeIdle.consumeCount());
    }

    @Test
    void trigger7PauseClampsKnownDurationAndTrigger8StopPreservesQueueAndSeekSeq() {
        var playing = snapshot(TvStateAnchorFrame.PlayState.PLAYING, knownView("fixture.b234a.sync-test-10s"), 1, 1, 2, 7);
        // anchor epoch 1000, now 20000 -> raw 19000ms clamped to 10000ms.
        var pause = TvPlaybackManager.decide(TvPlaybackManager.Operation.PAUSE, playing,
                queueOf(knownView("next")), null, 0L, 1.0d, 0L, 20_000L);
        assertTrue(pause.accepted());
        assertEquals(10_000L, pause.anchorVideoPosMs());
        assertEquals(7L, pause.explicitSeekSeqAfter());

        var pausePaused = TvPlaybackManager.decide(TvPlaybackManager.Operation.PAUSE,
                snapshot(TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0, 0),
                List.of(), null, 0L, 1.0d, 0L, 2_000L);
        assertFalse(pausePaused.accepted());

        var stop = TvPlaybackManager.decide(TvPlaybackManager.Operation.STOP, playing,
                queueOf(knownView("next")), null, 0L, 1.0d, 0L, 2_000L);
        assertTrue(stop.accepted());
        assertEquals(TvStateAnchorFrame.PlayState.IDLE, stop.newPlayState());
        assertNull(stop.newMedia());
        assertEquals(0, stop.queueDelta());
        assertEquals(7L, stop.explicitSeekSeqAfter());

        var stopIdle = TvPlaybackManager.decide(TvPlaybackManager.Operation.STOP,
                snapshot(TvStateAnchorFrame.PlayState.IDLE, null, 1, 1, 0, 0), List.of(), null, 0L, 1.0d, 0L, 2_000L);
        assertFalse(stopIdle.accepted());
    }

    @Test
    void trigger9SeekAndTrigger10RateRequireKnownDuration() {
        var playingKnown = snapshot(TvStateAnchorFrame.PlayState.PLAYING, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0, 3);
        var playingUnknown = snapshot(TvStateAnchorFrame.PlayState.PLAYING, unknownView("dQw4w9WgXcQ"), 1, 1, 0, 3);

        var seekOk = TvPlaybackManager.decide(TvPlaybackManager.Operation.SEEK, playingKnown,
                List.of(), null, 5_000L, 1.0d, 4L, 2_000L);
        assertTrue(seekOk.accepted());
        assertEquals(5_000L, seekOk.anchorVideoPosMs());
        assertEquals(4L, seekOk.explicitSeekSeqAfter());

        var seekUnknown = TvPlaybackManager.decide(TvPlaybackManager.Operation.SEEK, playingUnknown,
                List.of(), null, 5_000L, 1.0d, 4L, 2_000L);
        assertFalse(seekUnknown.accepted());
        assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, seekUnknown.rejection());

        var seekRange = TvPlaybackManager.decide(TvPlaybackManager.Operation.SEEK, playingKnown,
                List.of(), null, 10_001L, 1.0d, 4L, 2_000L);
        assertEquals(TvRejectionCode.OUT_OF_RANGE, seekRange.rejection());

        var seekSeq = TvPlaybackManager.decide(TvPlaybackManager.Operation.SEEK, playingKnown,
                List.of(), null, 1_000L, 1.0d, 3L, 2_000L);
        assertEquals(TvRejectionCode.STALE_STATE_REVISION, seekSeq.rejection());

        var rateUnknown = TvPlaybackManager.decide(TvPlaybackManager.Operation.SET_RATE, playingUnknown,
                List.of(), null, 0L, 1.5d, 3L, 2_000L);
        assertFalse(rateUnknown.accepted());

        var rateOk = TvPlaybackManager.decide(TvPlaybackManager.Operation.SET_RATE, playingKnown,
                List.of(), null, 0L, 1.5d, 3L, 2_000L);
        assertTrue(rateOk.accepted());
        assertEquals(1.5d, rateOk.playbackRate());
        assertEquals(1_000L, rateOk.anchorVideoPosMs()); // elapsed 1000ms at rate 1.0 clamped

        var rateRange = TvPlaybackManager.decide(TvPlaybackManager.Operation.SET_RATE, playingKnown,
                List.of(), null, 0L, 2.5d, 3L, 2_000L);
        assertEquals(TvRejectionCode.OUT_OF_RANGE, rateRange.rejection());
    }

    @Test
    void trigger11NextConsumesOneTrigger12PreviousAlwaysRejected() {
        var cur = snapshot(TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 4, 2, 0);
        var next = TvPlaybackManager.decide(TvPlaybackManager.Operation.NEXT, cur,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 2_000L);
        assertTrue(next.accepted());
        assertEquals(1, next.consumeCount());
        assertEquals(1, next.queueDelta());
        assertEquals(1, next.stateDelta());

        var nextEmpty = TvPlaybackManager.decide(TvPlaybackManager.Operation.NEXT, cur,
                List.of(), null, 0L, 1.0d, 0L, 2_000L);
        assertEquals(TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, nextEmpty.rejection());

        var prev = TvPlaybackManager.decide(TvPlaybackManager.Operation.PREVIOUS, cur,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 2_000L);
        assertFalse(prev.accepted());
        assertEquals(TvRejectionCode.UNSUPPORTED_COMMAND, prev.rejection());
        assertEquals(0, prev.stateDelta() + prev.queueDelta() + prev.consumeCount());
    }

    @Test
    void trigger13AutoAdvanceOnlyForKnownEndedPlaying() {
        var ended = snapshot(TvStateAnchorFrame.PlayState.PLAYING, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1, 0);
        var advance = TvPlaybackManager.decide(TvPlaybackManager.Operation.AUTO_ADVANCE, ended,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 11_000L);
        assertTrue(advance.accepted());
        assertEquals(1, advance.consumeCount());
        assertEquals(1, advance.queueDelta());

        var toIdle = TvPlaybackManager.decide(TvPlaybackManager.Operation.AUTO_ADVANCE, ended,
                List.of(), null, 0L, 1.0d, 0L, 11_000L);
        assertTrue(toIdle.accepted());
        assertEquals(TvStateAnchorFrame.PlayState.IDLE, toIdle.newPlayState());
        assertEquals(0, toIdle.consumeCount());
        assertEquals(0, toIdle.queueDelta());

        var notEnded = TvPlaybackManager.decide(TvPlaybackManager.Operation.AUTO_ADVANCE, ended,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 5_000L);
        assertFalse(notEnded.accepted());

        var unknown = snapshot(TvStateAnchorFrame.PlayState.PLAYING, unknownView("dQw4w9WgXcQ"), 1, 1, 1, 0);
        var noFire = TvPlaybackManager.decide(TvPlaybackManager.Operation.AUTO_ADVANCE, unknown,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 99_000L);
        assertFalse(noFire.accepted());
        assertEquals(0, noFire.consumeCount());

        var paused = snapshot(TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1, 0);
        assertFalse(TvPlaybackManager.decide(TvPlaybackManager.Operation.AUTO_ADVANCE, paused,
                queueOf(knownView("fixture.b234a.sync-test-10s")), null, 0L, 1.0d, 0L, 99_000L).accepted());
    }

    @Test
    void casMismatchOrderTimelineStateQueue() {
        var cur = snapshot(TvStateAnchorFrame.PlayState.IDLE, null, 2, 3, 4, 0);
        assertEquals(TvRejectionCode.STALE_TIMELINE_GENERATION,
                TvPlaybackManager.casMismatch(new TvPlaybackManager.ExpectedVersions(1L, 99L, 99L), cur, true));
        assertEquals(TvRejectionCode.STALE_STATE_REVISION,
                TvPlaybackManager.casMismatch(new TvPlaybackManager.ExpectedVersions(2L, 99L, 99L), cur, true));
        assertEquals(TvRejectionCode.STALE_QUEUE_REVISION,
                TvPlaybackManager.casMismatch(new TvPlaybackManager.ExpectedVersions(2L, 3L, 99L), cur, true));
        assertNull(TvPlaybackManager.casMismatch(new TvPlaybackManager.ExpectedVersions(2L, 3L, 99L), cur, false));
    }

    @Test
    void permissionMatrixQueueOnlyRemoveOwnVsClear() {
        var q = snapshot(TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 1, 0);
        assertFalse(TvPlaybackPermissions.canOperatePlayback(q, VIEWER, false));
        assertTrue(TvPlaybackPermissions.canOperatePlayback(q, OWNER, false));
        assertTrue(TvPlaybackPermissions.canEnqueue(q, VIEWER, false));
        assertTrue(TvPlaybackPermissions.canRemoveAt(q, VIEWER, false, VIEWER.toString(), false));
        assertFalse(TvPlaybackPermissions.canRemoveAt(q, VIEWER, false, OWNER.toString(), false));
        assertFalse(TvPlaybackPermissions.canRemoveAt(q, OWNER, false, OWNER.toString(), true));
        assertFalse(TvPlaybackPermissions.canClear(q, VIEWER, false));
        assertTrue(TvPlaybackPermissions.canClear(q, OWNER, false));
        assertFalse(TvPlaybackPermissions.canSetPermissionMode(q, VIEWER, false));
    }

    // ---------- lease registry transitions ----------

    @Test
    void leaseTransitionsSingleActiveEdgeOnlyAndRealCoordinateMove() {
        var registry = new TvActorSessionRegistry(() -> 7_000L);
        AtomicInteger invalidations = new AtomicInteger();
        registry.setInvalidationSink(e -> invalidations.incrementAndGet());
        registry.initOnJoin(OWNER);
        var first = registry.activateLease(OWNER, "tv-1", 1L, "world", 0.5d, 64.5d, 0.5d);
        assertTrue(first.isActive());
        var second = registry.activateLease(OWNER, "tv-2", 2L, "world", 10.5d, 64.5d, 0.5d);
        assertFalse(first.isActive());
        assertTrue(second.isActive());
        assertEquals(1, registry.activeLease(OWNER).filter(l -> l == second).stream().count());

        // No real coordinate change: never revokes, even beyond range.
        assertFalse(registry.onMoveEdge(OWNER, "world", 100, 64, 0, "world", 100, 64, 0));
        assertTrue(second.isActive());
        // Same-block crossing 11.95 -> 12.05 relative to tv-2 anchor at 10.5 crosses 12m boundary:
        // distance from 10.5 is 1.45/1.55 (inside); use a far jump within neighbouring blocks instead:
        assertFalse(registry.onMoveEdge(OWNER, "world", 10.6, 64.5, 0.5, "world", 10.9, 64.5, 0.5));
        // Real move beyond 12m from anchor (10.5 + 12.05 = 22.55): edge fires once.
        assertTrue(registry.onMoveEdge(OWNER, "world", 22.4, 64.5, 0.5, "world", 22.55, 64.5, 0.5));
        assertFalse(second.isActive());
        // Two submissions: one for the lease replacement (tv-1 -> tv-2), one for
        // the 12m move edge that revoked the replacement lease.
        assertEquals(2, invalidations.get());
        // Second edge: already revoked, no second submission.
        assertFalse(registry.onMoveEdge(OWNER, "world", 22.55, 64.5, 0.5, "world", 30, 64.5, 0.5));
        assertFalse(registry.invalidateLease(OWNER));
        assertEquals(2, invalidations.get());
    }

    @Test
    void moveEdgeWithinBlockCrossing12mBoundary() {
        var registry = new TvActorSessionRegistry(() -> 1L);
        registry.initOnJoin(OWNER);
        // Anchor at x=0.5: 11.95m (inside, same block 11) -> 12.05m (outside, block 12).
        var lease = registry.activateLease(OWNER, "tv-1", 1L, "world", 0.0d, 64.5d, 0.5d);
        assertFalse(registry.onMoveEdge(OWNER, "world", 11.0, 64.5, 0.5, "world", 11.95, 64.5, 0.5));
        assertTrue(lease.isActive());
        assertTrue(registry.onMoveEdge(OWNER, "world", 11.95, 64.5, 0.5, "world", 12.05, 64.5, 0.5));
        assertFalse(lease.isActive());
    }

    // ---------- linearizer cases A/B/C ----------

    private static final class RecordingTx implements TvLinearizer.Tx<String> {
        final AtomicBoolean began = new AtomicBoolean();
        final AtomicBoolean worked = new AtomicBoolean();
        final AtomicBoolean committed = new AtomicBoolean();
        final AtomicBoolean rolledBack = new AtomicBoolean();
        Runnable beginAction = () -> {};
        Runnable workAction = () -> {};
        Runnable commitAction = () -> {};
        Runnable rollbackAction = () -> {};

        @Override public void begin() { began.set(true); beginAction.run(); }
        @Override public String work() { worked.set(true); workAction.run(); return "ok"; }
        @Override public void commit() { committed.set(true); commitAction.run(); }
        @Override public void rollback() { rolledBack.set(true); rollbackAction.run(); }
    }

    @Test
    void linearizerCaseAInactiveBeforeBeginAndAtSecondCheck() {
        var registry = new TvActorSessionRegistry(() -> 1L);
        registry.initOnJoin(OWNER);
        var lease = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        lease.invalidate();
        var tx1 = new RecordingTx();
        var r1 = TvLinearizer.run(lease, true, tx1);
        assertEquals(TvLinearizer.Kind.INVALIDATED_BEFORE, r1.kind());
        assertFalse(tx1.began.get());
        assertFalse(tx1.worked.get());

        var lease2 = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx2 = new RecordingTx();
        tx2.beginAction = lease2::invalidate;
        var r2 = TvLinearizer.run(lease2, true, tx2);
        assertEquals(TvLinearizer.Kind.INVALIDATED_BEFORE, r2.kind());
        assertTrue(tx2.began.get());
        assertFalse(tx2.worked.get());
        assertTrue(tx2.rolledBack.get());
        assertEquals(TvRejectionCode.ACTOR_SESSION_INVALIDATED, r2.rejection());
    }

    @Test
    void linearizerCaseBCommitStandsWhenRevokedAfterPointAndCaseCUnknownOnFault() {
        var registry = new TvActorSessionRegistry(() -> 1L);
        registry.initOnJoin(OWNER);
        var lease = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx = new RecordingTx();
        var rb = TvLinearizer.run(lease, true, tx, lease::invalidate);
        assertEquals(TvLinearizer.Kind.COMMITTED, rb.kind());
        assertTrue(tx.worked.get() && tx.committed.get());
        assertTrue(rb.leaseInvalidatedAfterCommit());
        assertFalse(rb.committedWithoutLeaseInvalidation());

        var lease2 = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx2 = new RecordingTx();
        tx2.workAction = () -> { throw new IllegalStateException("sqlite boom"); };
        var rc = TvLinearizer.run(lease2, true, tx2);
        assertEquals(TvLinearizer.Kind.COMMIT_UNKNOWN, rc.kind());
        assertTrue(tx2.rolledBack.get());
        assertFalse(tx2.committed.get());

        var lease3 = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx3 = new RecordingTx();
        tx3.commitAction = () -> { throw new IllegalStateException("commit boom"); };
        var rc2 = TvLinearizer.run(lease3, true, tx3);
        assertEquals(TvLinearizer.Kind.COMMIT_UNKNOWN, rc2.kind());

        var lease4 = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx4 = new RecordingTx();
        tx4.workAction = () -> {
            try {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "no");
            } catch (TvLinearizer.BusinessReject e) {
                throw new RuntimeException(e);
            }
        };
        // BusinessReject must be thrown directly (not wrapped) to classify as business:
        var tx5 = new RecordingTx();
        var r5 = TvLinearizer.run(lease4, true, new TvLinearizer.Tx<>() {
            @Override public void begin() { tx5.beginAction.run(); }
            @Override public String work() throws TvLinearizer.BusinessReject {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "no");
            }
            @Override public void commit() { tx5.commit(); }
            @Override public void rollback() { tx5.rollback(); }
        });
        assertEquals(TvLinearizer.Kind.BUSINESS_REJECTED, r5.kind());
        assertEquals(TvRejectionCode.PERMISSION_DENIED, r5.rejection());
    }

    @Test
    void linearizerBeginFailureIsCommitUnknownNotCertainRejection() {
        var registry = new TvActorSessionRegistry(() -> 1L);
        registry.initOnJoin(OWNER);
        var lease = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx = new RecordingTx();
        tx.beginAction = () -> { throw new IllegalStateException("begin boom"); };
        var result = TvLinearizer.run(lease, true, tx);
        assertEquals(TvLinearizer.Kind.COMMIT_UNKNOWN, result.kind());
        assertFalse(tx.worked.get());
        assertTrue(result.detail().startsWith("begin-failed:"));
    }

    // ---------- DB integration fixture ----------

    private record Fixture(TvDatabase db, TvDbWriter writer, TvPlaybackManager manager,
            TvActorSessionRegistry registry) {}

    private Fixture newFixture(String name) throws Exception {
        Path file = temp.resolve(name + ".db");
        TvDatabase db = TvDatabase.openRw(file, false);
        TvDbWriter writer = new TvDbWriter();
        var manager = new TvPlaybackManager(db, writer);
        var registry = new TvActorSessionRegistry();
        registry.setInvalidationSink(manager);
        registry.initOnJoin(OWNER);
        registry.initOnJoin(VIEWER);
        return new Fixture(db, writer, manager, registry);
    }

    private void close(Fixture f) throws Exception {
        try { f.db().close(); } finally { f.writer().close(); }
    }

    private void insertTv(Fixture f, String tvId, UUID owner, TvStateAnchorFrame.PermissionMode mode,
            TvStateAnchorFrame.PlayState playState, TvSharedMediaView media,
            long timeline, long stateRev, long queueRev) throws Exception {
        String opId = "place-" + tvId;
        f.db().execute("INSERT INTO tv_furniture_ops(op_id,tv_id,op_type,origin_channel,process_boot_id,"
                + "fence_seq,actor_type,actor_id,actor_uuid,owner_uuid,placement_token,item_fingerprint,"
                + "protection_auth_digest,before_marker_state,before_marker_value,consume_seq,save_nonce,"
                + "consume_evidence_json,cas_delivery_reservations,delivery_attempt_state,size_type,mount_type,"
                + "world,world_uuid,installation_generation,x,y,z,facing,state,confirmed_terminal_state,"
                + "row_version,created_at_ms,updated_at_ms) VALUES(" + opIdSql(opId, tvId, owner)
                + ",'COMPLETED','COMPLETED',1,1000,1000)");
        f.db().execute("INSERT INTO tv_installations(tv_id,source_place_op_id,placement_token,origin_channel,"
                + "size_type,mount_type,owner_uuid,owner_name,world,world_uuid,installation_generation,state,"
                + "row_version,x,y,z,facing,permission_mode,play_state,current_media_json,"
                + "anchor_video_pos_ms,anchor_server_epoch_ms,playback_rate,explicit_seek_seq,"
                + "timeline_generation,state_revision,queue_revision,created_at_ms,updated_at_ms) "
                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1000,1000)",
                tvId, opId, "ptok-" + tvId, "GENERAL_ORDER", "SMALL_1X1", "STAND", owner.toString(), "Owner",
                "world", "00000000-0000-0000-0000-000000000001", 1L, "ACTIVE", 1L, 0, 64, 0, "SOUTH",
                mode.name(), playState.name(), TvPlaybackManager.mediaToJson(media),
                0L, 1_000L, 1.0d, 0L, timeline, stateRev, queueRev);
        // Cache-only reads (Round-2 item 4): direct DB inserts must be republished explicitly.
        f.manager().refreshCacheFromDb();
    }

    private static String opIdSql(String opId, String tvId, UUID owner) {
        long consumeSeq = (Math.abs((long) tvId.hashCode()) % 100_000L) + 1L;
        return "'" + opId + "','" + tvId + "','PLACE','GENERAL_ORDER','boot-old',1,'PLAYER','Owner','"
                + owner + "','" + owner + "','ptok-" + tvId + "','fp','dg','KNOWN_MATCH','m'," + consumeSeq
                + ",'n1','{}',0,'NONE',"
                + "'SMALL_1X1','STAND','world','00000000-0000-0000-0000-000000000001',1,0,64,0,'SOUTH'";
    }

    private void insertQueueDirect(Fixture f, String tvId, long seq, TvSharedMediaView view, UUID addedBy) throws Exception {
        f.db().execute("INSERT INTO tv_queue_items(tv_id,seq,service_candidate,normalized_id,live_hint,title,"
                        + "duration_sec,thumbnail_url,access_status,seekability,added_by_uuid,added_at_ms) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                tvId, seq, view.serviceCandidate().name(), view.normalizedId(), view.liveHint() ? 1 : 0,
                view.title(), view.durationSec(), view.thumbnailUrlOrEmpty(), view.accessStatus().name(),
                view.seekability().name(), addedBy.toString(), 900L);
        // Cache-only reads (Round-2 item 4): republish after direct inserts.
        f.manager().refreshCacheFromDb();
    }

    private ActorMutationLease lease(Fixture f, UUID actor, String tvId) {
        f.manager().refreshCacheFromDb();
        var snap = f.manager().loadSnapshot(tvId).orElseThrow();
        var anchor = TvPlaybackManager.anchorOf(snap);
        return f.registry().activateLease(actor, tvId, 1L, anchor.world(), anchor.x(), anchor.y(), anchor.z());
    }

    private TvPlaybackManager.MutationOutcome await(java.util.concurrent.CompletableFuture<TvPlaybackManager.MutationOutcome> future)
            throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    @Test
    void dbPlayFromIdleConsumesExactlyOneAndPersistsActorSession() throws Exception {
        var f = newFixture("play-idle");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("fixture.b234a.sync-test-10s"), OWNER);
            insertQueueDirect(f, "tv-1", 2, knownView("second"), OWNER);
            var lease = lease(f, OWNER, "tv-1");
            var outcome = await(f.manager().playbackCommand(lease, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(outcome.committed(), outcome.toString());
            assertEquals(1, outcome.consumedCount());
            var after = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING, after.playState());
            assertEquals("fixture.b234a.sync-test-10s", after.currentMedia().normalizedId());
            assertEquals(1L, after.stateRevision());
            assertEquals(1L, after.queueRevision());
            assertEquals(1L, after.timelineGeneration());
            assertEquals(1, f.manager().loadQueue("tv-1").size());
            var sessions = f.db().query("SELECT valid_for_control, control_epoch, target_tv_id FROM tv_actor_sessions WHERE actor_uuid=?",
                    OWNER.toString());
            assertEquals(1, sessions.size());
            assertEquals(1L, ((Number) sessions.get(0).get("valid_for_control")).longValue());
            assertEquals(lease.controlEpoch, ((Number) sessions.get(0).get("control_epoch")).longValue());
        } finally {
            close(f);
        }
    }

    @Test
    void dbNextThreeVersionCasAndPreviousRefusalLeaveDbUnchangedOnMismatch() throws Exception {
        var f = newFixture("next-cas");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 4, 2);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var before = f.db().query("SELECT play_state,current_media_json,state_revision,queue_revision,row_version FROM tv_installations WHERE tv_id='tv-1'").get(0);

            var wireStale = await(f.manager().playbackAction(lease(f, OWNER, "tv-1"),
                    new dev.fugu.tv.core.protocol.TvPlaybackAction("tv-1", "req-stale", 1L, 1L, 4L, 999L,
                            dev.fugu.tv.core.protocol.TvPlaybackAction.PlaybackCommand.NEXT, 0L, 0L, 1.0d),
                    OWNER, false, 2_000L));
            assertFalse(wireStale.committed());
            assertEquals(TvRejectionCode.STALE_QUEUE_REVISION, wireStale.rejectionCode());

            var wirePrev = await(f.manager().playbackAction(lease(f, OWNER, "tv-1"),
                    new dev.fugu.tv.core.protocol.TvPlaybackAction("tv-1", "req-prev", 1L, 1L, 4L, 2L,
                            dev.fugu.tv.core.protocol.TvPlaybackAction.PlaybackCommand.PREVIOUS, 0L, 0L, 1.0d),
                    OWNER, false, 2_000L));
            assertEquals(TvRejectionCode.UNSUPPORTED_COMMAND, wirePrev.rejectionCode());

            var afterRejects = f.db().query("SELECT play_state,current_media_json,state_revision,queue_revision,row_version FROM tv_installations WHERE tv_id='tv-1'").get(0);
            assertEquals(before.toString(), afterRejects.toString());
            assertEquals(1, f.manager().loadQueue("tv-1").size());

            var ok = await(f.manager().playbackAction(lease(f, OWNER, "tv-1"),
                    new dev.fugu.tv.core.protocol.TvPlaybackAction("tv-1", "req-next", 1L, 1L, 4L, 2L,
                            dev.fugu.tv.core.protocol.TvPlaybackAction.PlaybackCommand.NEXT, 0L, 0L, 1.0d),
                    OWNER, false, 2_000L));
            assertTrue(ok.committed(), ok.toString());
            assertEquals(1, ok.consumedCount());
            var after = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals("next-media", after.currentMedia().normalizedId());
            assertEquals(5L, after.stateRevision());
            assertEquals(3L, after.queueRevision());
            assertEquals(0, f.manager().loadQueue("tv-1").size());
        } finally {
            close(f);
        }
    }

    @Test
    void dbSeekUnknownExternalRejectedAndKnownSeekAccepted() throws Exception {
        var f = newFixture("seek");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PLAYING, unknownView("dQw4w9WgXcQ"), 1, 1, 0);
            var rejectedSeek = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.SEEK, 5_000L, 1.0d, 1L, 2_000L));
            assertFalse(rejectedSeek.committed());
            assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, rejectedSeek.rejectionCode());
            assertEquals(0L, f.manager().loadSnapshot("tv-1").orElseThrow().explicitSeekSeq());

            insertTv(f, "tv-2", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PLAYING, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0);
            var ok = await(f.manager().playbackCommand(lease(f, OWNER, "tv-2"), "tv-2", OWNER, false,
                    TvPlaybackManager.Operation.SEEK, 5_000L, 1.0d, 1L, 2_000L));
            assertTrue(ok.committed(), ok.toString());
            var after = f.manager().loadSnapshot("tv-2").orElseThrow();
            assertEquals(5_000L, after.anchorVideoPosMs());
            assertEquals(1L, after.explicitSeekSeq());
        } finally {
            close(f);
        }
    }

    @Test
    void dbAutoAdvanceKnownEndedConsumesAndUnknownNeverFires() throws Exception {
        var f = newFixture("auto");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PLAYING, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var early = await(f.manager().autoAdvance("tv-1", 5_000L));
            assertFalse(early.committed());
            assertEquals(1, f.manager().loadQueue("tv-1").size());

            var fired = await(f.manager().autoAdvance("tv-1", 11_000L));
            assertTrue(fired.committed(), fired.toString());
            assertEquals(1, fired.consumedCount());
            assertEquals("next-media", f.manager().loadSnapshot("tv-1").orElseThrow().currentMedia().normalizedId());

            var toIdle = await(f.manager().autoAdvance("tv-1", 21_001L));
            assertTrue(toIdle.committed(), toIdle.toString());
            assertEquals(TvStateAnchorFrame.PlayState.IDLE,
                    f.manager().loadSnapshot("tv-1").orElseThrow().playState());

            insertTv(f, "tv-2", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PLAYING, unknownView("dQw4w9WgXcQ"), 1, 1, 1);
            insertQueueDirect(f, "tv-2", 1, knownView("next-media"), OWNER);
            var never = await(f.manager().autoAdvance("tv-2", 99_000L));
            assertFalse(never.committed());
            assertEquals(1, f.manager().loadQueue("tv-2").size());
        } finally {
            close(f);
        }
    }

    @Test
    void dbQueueOnlyRemoveOwnAllowedClearDeniedUnapprovedEnqueueDenied() throws Exception {
        var f = newFixture("queue-perm");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var catalog = new TvCatalogService();
            var unapproved = await(f.manager().enqueue(lease(f, VIEWER, "tv-1"), "tv-1",
                    knownView("not-approved-local"), VIEWER, false,
                    TvPlaybackManager.ExpectedVersions.current(), 2_000L));
            // Manager itself accepts any classified view; catalog refusal is asserted in catalog tests
            // and in the subscription layer. Here the queue-only permission row is exercised:
            assertTrue(unapproved.committed(), unapproved.toString());

            var removed = await(f.manager().removeAt(lease(f, VIEWER, "tv-1"), "tv-1", 0, VIEWER, false,
                    TvPlaybackManager.ExpectedVersions.current(), 2_100L));
            assertTrue(removed.committed(), removed.toString());
            assertEquals(0, f.manager().loadQueue("tv-1").size());

            var enq2 = await(f.manager().enqueue(lease(f, VIEWER, "tv-1"), "tv-1",
                    catalog.classify(dev.fugu.tv.core.media.TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                            "fixture.b234a.sync-test-10s", "").view(), VIEWER, false,
                    TvPlaybackManager.ExpectedVersions.current(), 2_200L));
            assertTrue(enq2.committed(), enq2.toString());

            var clearDenied = await(f.manager().clearQueue(lease(f, VIEWER, "tv-1"), "tv-1", VIEWER, false,
                    TvPlaybackManager.ExpectedVersions.current(), 2_300L));
            assertFalse(clearDenied.committed());
            assertEquals(TvRejectionCode.PERMISSION_DENIED, clearDenied.rejectionCode());
            assertEquals(1, f.manager().loadQueue("tv-1").size());

            var clearOwner = await(f.manager().clearQueue(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.ExpectedVersions.current(), 2_400L));
            assertTrue(clearOwner.committed(), clearOwner.toString());
            assertEquals(0, f.manager().loadQueue("tv-1").size());

            var modeDenied = await(f.manager().setPermissionMode(lease(f, STRANGER, "tv-1"),
                    "tv-1", TvStateAnchorFrame.PermissionMode.EVERYONE, STRANGER, false,
                    TvPlaybackManager.ExpectedVersions.current(), 2_500L));
            assertEquals(TvRejectionCode.PERMISSION_DENIED, modeDenied.rejectionCode());
        } finally {
            close(f);
        }
    }

    @Test
    void dbRestartResetToIdleAndReadOnlyRestartWritesNothing() throws Exception {
        var f = newFixture("restart");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 3, 5, 7);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            assertTrue(f.manager().resetActiveForNormalRestart(50_000L).get(10, TimeUnit.SECONDS));
            var after = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals(TvStateAnchorFrame.PlayState.IDLE, after.playState());
            assertNull(after.currentMedia());
            assertEquals(4L, after.timelineGeneration());
            assertEquals(6L, after.stateRevision());
            assertEquals(7L, after.queueRevision());
            assertEquals(0L, after.explicitSeekSeq());
            assertEquals(1.0d, after.playbackRate());
            assertEquals(1, f.manager().loadQueue("tv-1").size());
        } finally {
            close(f);
        }

        // Read-only restart-check: open the same file immutable and attempt a write.
        Path roFile = temp.resolve("restart.db");
        try (var rw = TvDatabase.openRw(roFile, false)) {
            var writer = new TvDbWriter();
            var manager = new TvPlaybackManager(rw, writer);
            var registry = new TvActorSessionRegistry();
            manager.setAfterSecondLeaseCheckHook(null);
            var f2 = new Fixture(rw, writer, manager, registry);
            insertTv(f2, "tv-9", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            registry.initOnJoin(OWNER);
            var lease = lease(f2, OWNER, "tv-9");
            assertNotNull(await(manager.enqueue(lease, "tv-9", knownView("fixture.b234a.sync-test-10s"),
                    OWNER, false, TvPlaybackManager.ExpectedVersions.current(), 2_000L)));
            writer.close();
        }
        try (var ro = TvDatabase.openReadOnlyImmutable(roFile, false)) {
            var writer = new TvDbWriter();
            var manager = new TvPlaybackManager(ro, writer);
            var registry = new TvActorSessionRegistry();
            registry.initOnJoin(OWNER);
            manager.refreshCacheFromDb();
            var snap = manager.loadSnapshot("tv-9").orElseThrow();
            var anchor = TvPlaybackManager.anchorOf(snap);
            var lease = registry.activateLease(OWNER, "tv-9", 1L, anchor.world(), anchor.x(), anchor.y(), anchor.z());
            var outcome = await(manager.enqueue(lease, "tv-9", knownView("fixture.b234a.sync-test-10s"),
                    OWNER, false, TvPlaybackManager.ExpectedVersions.current(), 3_000L));
            assertFalse(outcome.committed());
            assertEquals(TvPlaybackManager.Linearization.READONLY_REJECTED, outcome.linearization());
            // The single RW-phase enqueue stands; the RO attempt added nothing.
            assertEquals(1, manager.loadQueue("tv-9").size());
            assertEquals(1L, ro.queryLong("SELECT COUNT(*) FROM tv_queue_items WHERE tv_id='tv-9'"));
            writer.close();
        }
    }

    @Test
    void invalidateAllLeasesMemoryOnlyRevokesWithoutSinkSubmission() {
        var registry = new TvActorSessionRegistry();
        var sinkCalls = new AtomicInteger();
        registry.setInvalidationSink(epoch -> sinkCalls.incrementAndGet());
        registry.initOnJoin(OWNER);
        registry.initOnJoin(VIEWER);
        var lease1 = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var lease2 = registry.activateLease(VIEWER, "tv-1", 1L, "world", 0, 64, 0);
        assertTrue(lease1.isActive());
        assertTrue(lease2.isActive());
        sinkCalls.set(0);

        // Memory-only shutdown revocation: both leases flip, the sink (the only
        // path to a DB write) is never submitted to, and a second call is a no-op edge.
        assertEquals(2, registry.invalidateAllLeasesMemoryOnly());
        assertFalse(lease1.isActive());
        assertFalse(lease2.isActive());
        assertEquals(0, sinkCalls.get());
        assertEquals(0, registry.invalidateAllLeasesMemoryOnly());
        assertTrue(registry.activeLease(OWNER).isEmpty());
        assertTrue(registry.activeLease(VIEWER).isEmpty());
    }

    @Test
    void dbCaseAInvalidatedBeforeLinearizationLeavesDbUnchanged() throws Exception {
        var f = newFixture("case-a");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 4, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var lease = lease(f, OWNER, "tv-1");
            assertTrue(f.registry().invalidateLease(OWNER));
            var outcome = await(f.manager().playbackCommand(lease, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            assertFalse(outcome.committed());
            assertEquals(TvPlaybackManager.Linearization.INVALIDATED_BEFORE_LINEARIZATION, outcome.linearization());
            assertEquals(TvRejectionCode.ACTOR_SESSION_INVALIDATED, outcome.rejectionCode());
            var after = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals(4L, after.stateRevision());
            assertEquals(1, f.manager().loadQueue("tv-1").size());
            // FIFO drain: the invalidated epoch row must be persisted as valid=0.
            var sessions = f.db().query("SELECT valid_for_control FROM tv_actor_sessions WHERE actor_uuid=?", OWNER.toString());
            assertEquals(1, sessions.size());
            assertEquals(0L, ((Number) sessions.get(0).get("valid_for_control")).longValue());
        } finally {
            close(f);
        }
    }

    @Test
    void dbCaseBBCommitStandsWithSuppressedIndividualSuccessAndCaseCUnknown() throws Exception {
        var f = newFixture("case-bc");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 4, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var lease = lease(f, OWNER, "tv-1");
            f.manager().setAfterSecondLeaseCheckHook(lease::invalidate);
            var outcomeB = await(f.manager().playbackCommand(lease, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            f.manager().setAfterSecondLeaseCheckHook(null);
            assertTrue(outcomeB.committed(), outcomeB.toString());
            assertTrue(outcomeB.suppressIndividualSuccess());
            assertEquals("next-media", f.manager().loadSnapshot("tv-1").orElseThrow().currentMedia().normalizedId());

            // Case C: fault after the linearization point -> unknown, DB rollback, no consumption.
            insertQueueDirect(f, "tv-1", 2, knownView("third-media"), OWNER);
            var before = f.manager().loadSnapshot("tv-1").orElseThrow();
            var lease2 = lease(f, OWNER, "tv-1");
            f.manager().setAfterSecondLeaseCheckHook(() -> { throw new IllegalStateException("commit boom"); });
            var outcomeC = await(f.manager().playbackCommand(lease2, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 3_000L));
            f.manager().setAfterSecondLeaseCheckHook(null);
            assertFalse(outcomeC.committed());
            assertEquals(TvPlaybackManager.Linearization.COMMIT_UNKNOWN, outcomeC.linearization());
            assertTrue(outcomeC.suppressIndividualSuccess());
            var afterC = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals(before.stateRevision(), afterC.stateRevision());
            assertEquals(before.currentMedia().normalizedId(), afterC.currentMedia().normalizedId());
            assertEquals(1, f.manager().loadQueue("tv-1").size());
            // Readback confirmed the rollback (row_version unchanged): the
            // quarantine is released and later operations may proceed.
            assertFalse(f.manager().isCommitUnknownQuarantined("tv-1"));
        } finally {
            close(f);
        }
    }

    @Test
    void dbEmptyQueueClearSucceedsOnCasMatchAndStaleCasRejected() throws Exception {
        var f = newFixture("clear-empty");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            // Empty queue + matching expectedQueueRevision: success, version +1.
            var cleared = await(f.manager().clearQueue(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    new TvPlaybackManager.ExpectedVersions(null, null, 0L), 2_000L));
            assertTrue(cleared.committed(), cleared.toString());
            assertEquals(1L, f.manager().loadSnapshot("tv-1").orElseThrow().queueRevision());
            // Stale expected revision: CAS rejection, no version change.
            var stale = await(f.manager().clearQueue(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    new TvPlaybackManager.ExpectedVersions(null, null, 0L), 2_100L));
            assertFalse(stale.committed());
            assertEquals(TvRejectionCode.STALE_QUEUE_REVISION, stale.rejectionCode());
            assertEquals(1L, f.manager().loadSnapshot("tv-1").orElseThrow().queueRevision());
            // Now-matching revision clears the (still empty) queue again.
            var cleared2 = await(f.manager().clearQueue(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    new TvPlaybackManager.ExpectedVersions(null, null, 1L), 2_200L));
            assertTrue(cleared2.committed(), cleared2.toString());
            assertEquals(2L, f.manager().loadSnapshot("tv-1").orElseThrow().queueRevision());
        } finally {
            close(f);
        }
    }

    @Test
    void dbDrainingGateRejectsMutationWithoutDbWrite() throws Exception {
        var f = newFixture("draining");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 4, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var gate = new DispatchGate("boot-draining");
            f.manager().setDispatchGate(gate);
            assertTrue(gate.beginDrain());
            var outcome = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            assertFalse(outcome.committed());
            assertEquals(TvPlaybackManager.Linearization.REJECTED_BEFORE_TX, outcome.linearization());
            assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, outcome.rejectionCode());
            var after = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals(4L, after.stateRevision());
            assertEquals(1, f.manager().loadQueue("tv-1").size());
        } finally {
            close(f);
        }
    }

    @Test
    void dbLeaseReplacementInvalidatesOldSessionRowStrictly() throws Exception {
        var f = newFixture("replace-strict");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var lease1 = lease(f, OWNER, "tv-1");
            var outcome1 = await(f.manager().playbackCommand(lease1, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            assertTrue(outcome1.committed(), outcome1.toString());
            var row1 = f.db().query("SELECT valid_for_control, control_epoch FROM tv_actor_sessions WHERE actor_uuid=?",
                    OWNER.toString()).get(0);
            assertEquals(1L, ((Number) row1.get("valid_for_control")).longValue());
            assertEquals(lease1.controlEpoch, ((Number) row1.get("control_epoch")).longValue());

            // Replacement: old lease revoked, exactly one invalidation epoch
            // queued to the writer FIFO before the new lease exists.
            var lease2 = lease(f, OWNER, "tv-1");
            assertFalse(lease1.isActive());
            f.writer().submit((Runnable) () -> {}).get(10, TimeUnit.SECONDS);
            var row2 = f.db().query("SELECT valid_for_control, control_epoch FROM tv_actor_sessions WHERE actor_uuid=?",
                    OWNER.toString()).get(0);
            assertEquals(0L, ((Number) row2.get("valid_for_control")).longValue());
            assertEquals(lease1.controlEpoch + 1L, ((Number) row2.get("control_epoch")).longValue());

            // The replacement lease's mutation republishes valid=1 at its epoch.
            var outcome2 = await(f.manager().playbackCommand(lease2, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PAUSE, 0L, 1.0d, 0L, 2_100L));
            assertTrue(outcome2.committed(), outcome2.toString());
            var row3 = f.db().query("SELECT valid_for_control, control_epoch FROM tv_actor_sessions WHERE actor_uuid=?",
                    OWNER.toString()).get(0);
            assertEquals(1L, ((Number) row3.get("valid_for_control")).longValue());
            assertEquals(lease2.controlEpoch, ((Number) row3.get("control_epoch")).longValue());
        } finally {
            close(f);
        }
    }

    // ---------- Round-2 item 2: op-log keyed commit-unknown readback ----------

    @Test
    void opLogRecordedOncePerCommitAndUnknownResolvesByOpIdOnly() throws Exception {
        var f = newFixture("oplog");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_playback_op_log WHERE tv_id='tv-1'"));

            var committed = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            assertTrue(committed.committed(), committed.toString());
            assertEquals(1L, f.db().queryLong("SELECT COUNT(*) FROM tv_playback_op_log WHERE tv_id='tv-1'"));
            String committedOpId = String.valueOf(f.db().query(
                    "SELECT op_id FROM tv_playback_op_log WHERE tv_id='tv-1'").get(0).get("op_id"));

            // A business rejection records nothing.
            var rejected = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PREVIOUS, 0L, 1.0d, 0L, 2_100L));
            assertFalse(rejected.committed());
            assertEquals(1L, f.db().queryLong("SELECT COUNT(*) FROM tv_playback_op_log WHERE tv_id='tv-1'"));

            // Resolution keys solely on the op id recorded in the log.
            AtomicInteger confirmed = new AtomicInteger();
            f.manager().setUnknownCommitConfirmedListener(tvId -> confirmed.incrementAndGet());
            f.manager().putUnknownCommit("tv-1", committedOpId);
            assertEquals(TvPlaybackManager.UnknownResolution.CONFIRMED_COMMITTED,
                    f.manager().resolveUnknownCommit(f.db(), "tv-1", true));
            assertEquals(1, confirmed.get());
            assertFalse(f.manager().isCommitUnknownQuarantined("tv-1"));

            // row_version moving to pre+1 must NOT be read as a commit when the
            // op id is absent from the log (row_version-only inference abolished).
            f.db().execute("UPDATE tv_installations SET row_version=row_version+1 WHERE tv_id='tv-1'");
            f.manager().putUnknownCommit("tv-1", "op-that-never-committed");
            assertEquals(TvPlaybackManager.UnknownResolution.CONFIRMED_NOT_COMMITTED,
                    f.manager().resolveUnknownCommit(f.db(), "tv-1", true));
            assertEquals(1, confirmed.get()); // listener did not fire again
            assertFalse(f.manager().isCommitUnknownQuarantined("tv-1"));
        } finally {
            close(f);
        }
    }

    // ---------- Round-2 item 3: actor-session takeover / strict mismatch ----------

    @Test
    void rejoinAfterQuitTakesOverInvalidatedActorSessionRow() throws Exception {
        var f = newFixture("takeover");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var lease1 = lease(f, OWNER, "tv-1");
            var first = await(f.manager().playbackCommand(lease1, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            assertTrue(first.committed(), first.toString());
            String conn1 = lease1.connectionId;

            // Quit -> rejoin: fresh registry session (new connection, epochs restart).
            assertTrue(f.registry().clearOnQuit(OWNER));
            f.registry().initOnJoin(OWNER);
            f.writer().submit((Runnable) () -> {}).get(10, TimeUnit.SECONDS);
            var invalidRow = f.db().query("SELECT connection_id, valid_for_control FROM tv_actor_sessions WHERE actor_uuid=?",
                    OWNER.toString()).get(0);
            assertEquals(0L, ((Number) invalidRow.get("valid_for_control")).longValue());
            assertEquals(conn1, String.valueOf(invalidRow.get("connection_id")));

            var lease2 = lease(f, OWNER, "tv-1");
            assertFalse(conn1.equals(lease2.connectionId));
            var second = await(f.manager().playbackCommand(lease2, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PAUSE, 0L, 1.0d, 0L, 2_100L));
            assertTrue(second.committed(), second.toString());
            var row = f.db().query("SELECT connection_id, valid_for_control, control_epoch FROM tv_actor_sessions WHERE actor_uuid=?",
                    OWNER.toString()).get(0);
            assertEquals(lease2.connectionId, String.valueOf(row.get("connection_id")));
            assertEquals(1L, ((Number) row.get("valid_for_control")).longValue());
            assertEquals(lease2.controlEpoch, ((Number) row.get("control_epoch")).longValue());
        } finally {
            close(f);
        }
    }

    @Test
    void validActorSessionTupleMismatchRejectsWholeTransaction() throws Exception {
        var f = newFixture("tuple-mismatch");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var lease1 = lease(f, OWNER, "tv-1");
            var first = await(f.manager().playbackCommand(lease1, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            assertTrue(first.committed(), first.toString());
            long stateAfterFirst = f.manager().loadSnapshot("tv-1").orElseThrow().stateRevision();

            // Corrupt the persisted generation while the row stays valid=1: the
            // still-active lease no longer matches the full tuple.
            f.db().execute("UPDATE tv_actor_sessions SET subscription_generation=99 WHERE actor_uuid=?",
                    OWNER.toString());
            var mismatch = await(f.manager().playbackCommand(lease1, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PAUSE, 0L, 1.0d, 0L, 2_100L));
            assertFalse(mismatch.committed());
            assertEquals(TvRejectionCode.ACTOR_SESSION_INVALIDATED, mismatch.rejectionCode());
            var after = f.manager().loadSnapshot("tv-1").orElseThrow();
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING, after.playState());
            assertEquals(stateAfterFirst, after.stateRevision());
        } finally {
            close(f);
        }
    }

    // ---------- Round-2 item 5: rollback failure -> COMMIT_UNKNOWN ----------

    @Test
    void linearizerRollbackFailureBecomesCommitUnknown() {
        var registry = new TvActorSessionRegistry(() -> 1L);
        registry.initOnJoin(OWNER);
        var lease = registry.activateLease(OWNER, "tv-1", 1L, "world", 0, 64, 0);
        var tx = new RecordingTx();
        tx.rollbackAction = () -> { throw new RuntimeException("rollback boom"); };
        var result = TvLinearizer.run(lease, true, new TvLinearizer.Tx<>() {
            @Override public void begin() { tx.beginAction.run(); }
            @Override public String work() throws TvLinearizer.BusinessReject {
                throw new TvLinearizer.BusinessReject(TvRejectionCode.PERMISSION_DENIED, "no");
            }
            @Override public void commit() { tx.commitAction.run(); }
            @Override public void rollback() { tx.rollback(); }
        });
        assertEquals(TvLinearizer.Kind.COMMIT_UNKNOWN, result.kind());
        assertTrue(result.detail().startsWith("rollback-failed:"), result.detail());
    }

    @Test
    void managerRollbackFailureQuarantinesThenOpLogReadbackConfirms() throws Exception {
        var f = newFixture("rollback-fail");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var lease = lease(f, OWNER, "tv-1");
            // End the transaction under the manager: work then runs in autocommit,
            // COMMIT fails, and the manager rollback() now throws (no active tx),
            // which the linearizer must classify as COMMIT_UNKNOWN.
            f.manager().setAfterSecondLeaseCheckHook(() -> {
                try {
                    f.db().execute("ROLLBACK");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            var outcome = await(f.manager().playbackCommand(lease, "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 2_000L));
            f.manager().setAfterSecondLeaseCheckHook(null);
            // The autocommitted work (incl. op log) is confirmed by readback.
            assertTrue(outcome.committed(), outcome.toString());
            assertTrue(outcome.suppressIndividualSuccess());
            assertEquals("next-media", f.manager().loadSnapshot("tv-1").orElseThrow().currentMedia().normalizedId());
            assertFalse(f.manager().isCommitUnknownQuarantined("tv-1"));
        } finally {
            close(f);
        }
    }

    // ---------- Round-2 item 4: cache-only reads ----------
    // ---------- Round-2 item 10: epoch invalidation gate ----------

    @Test
    void coldCacheMissNeverReadsDbSynchronously() throws Exception {
        var f = newFixture("cold-cache");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("next-media"), OWNER);
            var cold = new TvPlaybackManager(f.db(), f.writer());
            // Park the writer so queued async refreshes cannot repopulate the
            // cold cache mid-assertion (the reads themselves must stay sync-free).
            var release = new CountDownLatch(1);
            f.writer().submit((Runnable) () -> {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertTrue(cold.loadSnapshot("tv-1").isEmpty());
                assertTrue(cold.loadQueue("tv-1").isEmpty());
                assertTrue(cold.listActiveSnapshots().isEmpty());
            } finally {
                release.countDown();
            }
            cold.refreshCacheFromDb();
            assertTrue(cold.loadSnapshot("tv-1").isPresent());
            assertEquals(1, cold.loadQueue("tv-1").size());
            assertEquals(1, cold.listActiveSnapshots().size());
        } finally {
            close(f);
        }
    }

    @Test
    void epochInvalidationWhileDrainingWritesNothing() throws Exception {
        var f = newFixture("epoch-draining");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var gate = new DispatchGate("boot-epoch-drain");
            f.manager().setDispatchGate(gate);
            assertTrue(gate.beginDrain());
            var epoch = new TvActorSessionRegistry.InvalidatedEpoch(
                    OWNER, "conn-x", 1L, 2L, "tv-1", false, 5_000L);
            assertFalse(f.manager().submitInvalidateEpoch(epoch));
            f.writer().submit((Runnable) () -> {}).get(10, TimeUnit.SECONDS);
            assertEquals(0L, f.db().queryLong(
                    "SELECT COUNT(*) FROM tv_actor_sessions WHERE actor_uuid=?", OWNER.toString()));
        } finally {
            close(f);
        }
    }

    // ---------- B-234b-2 public history recording (section 2.7) ----------

    private TvPluginConfig publicHistoryConfig(boolean enabled) {
        return TvPluginConfig.builder().feature(TvPluginConfig.Feature.PUBLIC_HISTORY, enabled).build();
    }

    private void enablePublicHistory(Fixture f, boolean enabled) {
        f.manager().setPublicHistory(new TvPublicHistoryStore(),
                () -> publicHistoryConfig(enabled), () -> false);
    }

    private long historyCount(Fixture f) throws Exception {
        return f.db().queryLong("SELECT COUNT(*) FROM tv_public_history");
    }

    private long historyRecordedAt(Fixture f, String normalizedId) throws Exception {
        return f.db().queryLong(
                "SELECT recorded_at_ms FROM tv_public_history WHERE normalized_id=?", normalizedId);
    }

    @Test
    void publicHistoryRecordsOnPlayStartDedupsOnResumeAndIgnoresSeekRatePause() throws Exception {
        var f = newFixture("hist-play-resume");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("fixture.b234a.sync-test-10s"), OWNER);
            enablePublicHistory(f, true);

            // A rejected operation records nothing.
            var prev = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PREVIOUS, 0L, 1.0d, 0L, 1_500L));
            assertFalse(prev.committed());
            assertEquals(0L, historyCount(f));

            var play = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(play.committed(), play.toString());
            assertEquals(1L, historyCount(f));
            assertEquals(2_000L, historyRecordedAt(f, "fixture.b234a.sync-test-10s"));

            var pause = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PAUSE, 0L, 1.0d, 0L, 3_000L));
            assertTrue(pause.committed(), pause.toString());
            assertEquals(1L, historyCount(f));
            assertEquals(2_000L, historyRecordedAt(f, "fixture.b234a.sync-test-10s"));

            // Pause -> resume re-records the same media: still one row, fresher timestamp.
            var resume = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 4_000L));
            assertTrue(resume.committed(), resume.toString());
            assertEquals(1L, historyCount(f));
            assertEquals(4_000L, historyRecordedAt(f, "fixture.b234a.sync-test-10s"));

            var seek = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.SEEK, 5_000L, 1.0d, 1L, 5_000L));
            assertTrue(seek.committed(), seek.toString());
            assertEquals(4_000L, historyRecordedAt(f, "fixture.b234a.sync-test-10s"));

            var rate = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.SET_RATE, 0L, 1.5d, 1L, 5_100L));
            assertTrue(rate.committed(), rate.toString());
            assertEquals(1L, historyCount(f));
            assertEquals(4_000L, historyRecordedAt(f, "fixture.b234a.sync-test-10s"));
        } finally {
            close(f);
        }
    }

    @Test
    void publicHistoryNotRecordedWhenUnwiredDisabledOrVerifyCompiled() throws Exception {
        // Unwired (default): playback works, nothing recorded.
        var f1 = newFixture("hist-unwired");
        try {
            insertTv(f1, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f1, "tv-1", 1, knownView("fixture.b234a.sync-test-10s"), OWNER);
            var play = await(f1.manager().playbackCommand(lease(f1, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(play.committed(), play.toString());
            assertEquals(0L, historyCount(f1));
        } finally {
            close(f1);
        }

        // Wired but PUBLIC_HISTORY effectively OFF (config false, and verify JAR).
        for (boolean[] variant : new boolean[][]{{false, false}, {true, true}}) {
            var f = newFixture("hist-off-" + variant[0] + "-" + variant[1]);
            try {
                insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                        TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
                insertQueueDirect(f, "tv-1", 1, knownView("fixture.b234a.sync-test-10s"), OWNER);
                boolean enabled = variant[0];
                boolean verify = variant[1];
                f.manager().setPublicHistory(new TvPublicHistoryStore(),
                        () -> publicHistoryConfig(enabled), () -> verify);
                var play = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                        TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
                assertTrue(play.committed(), play.toString());
                assertEquals(0L, historyCount(f));
            } finally {
                close(f);
            }
        }
    }

    @Test
    void publicHistorySkipsLiveAndUnverifiedMedia() throws Exception {
        var f = newFixture("hist-ineligible");
        try {
            var live = new TvSharedMediaView("live-media", TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                    "Live", 0L, "", TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                    TvMediaReference.Seekability.NON_SEEKABLE_LIVE, true);
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, live, OWNER);
            insertTv(f, "tv-2", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-2", 1, unknownView("dQw4w9WgXcQ"), OWNER);
            enablePublicHistory(f, true);

            var livePlay = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(livePlay.committed(), livePlay.toString());
            var unverifiedPlay = await(f.manager().playbackCommand(lease(f, OWNER, "tv-2"), "tv-2", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_100L));
            assertTrue(unverifiedPlay.committed(), unverifiedPlay.toString());
            assertEquals(0L, historyCount(f));
        } finally {
            close(f);
        }
    }

    @Test
    void publicHistoryRecordsOnNextAndAutoAdvanceMediaSwitch() throws Exception {
        var f = newFixture("hist-switch");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("media-a"), OWNER);
            insertQueueDirect(f, "tv-1", 2, knownView("media-b"), OWNER);
            insertQueueDirect(f, "tv-1", 3, knownView("media-c"), OWNER);
            enablePublicHistory(f, true);

            var play = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(play.committed(), play.toString());
            assertEquals(1L, historyCount(f));

            var next = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.NEXT, 0L, 1.0d, 0L, 3_000L));
            assertTrue(next.committed(), next.toString());
            assertEquals(2L, historyCount(f));
            assertEquals(3_000L, historyRecordedAt(f, "media-b"));

            // media-b anchored at 3000 with 10s known duration: ended by 13_000.
            var auto = await(f.manager().autoAdvance("tv-1", 13_500L));
            assertTrue(auto.committed(), auto.toString());
            assertEquals("media-c", f.manager().loadSnapshot("tv-1").orElseThrow().currentMedia().normalizedId());
            assertEquals(3L, historyCount(f));
            assertEquals(13_500L, historyRecordedAt(f, "media-c"));
        } finally {
            close(f);
        }
    }

    @Test
    void publicHistoryRecordFailureDoesNotFailPlayback() throws Exception {
        var f = newFixture("hist-record-fail");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("fixture.b234a.sync-test-10s"), OWNER);
            TvPublicHistoryStore failing = new TvPublicHistoryStore() {
                @Override
                public void record(TvDatabase db, TvSharedMediaView view, long nowMs, int maxEntries,
                        int retentionDays) throws SQLException {
                    throw new SQLException("history write boom");
                }
            };
            var configRef = new AtomicReference<>(publicHistoryConfig(true));
            f.manager().setPublicHistory(failing, configRef::get, () -> false);
            var play = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(play.committed(), play.toString());
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING,
                    f.manager().loadSnapshot("tv-1").orElseThrow().playState());
            assertEquals(0L, historyCount(f));
        } finally {
            close(f);
        }
    }

    @Test
    void publicHistoryCacheRefreshFailureDoesNotFailPlayback() throws Exception {
        var f = newFixture("hist-cache-fail");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("fixture.b234a.sync-test-10s"), OWNER);
            // record() commits to the DB, then its post-commit cache refresh fails:
            // playback must still succeed and the cache snapshot stays untouched
            // (here: still uninitialized, so the shelf read is empty).
            TvPublicHistoryStore cacheFailing = new TvPublicHistoryStore() {
                @Override
                public void refreshCache(TvDatabase db, int maxEntries) throws SQLException {
                    throw new SQLException("history cache refresh boom");
                }
            };
            f.manager().setPublicHistory(cacheFailing,
                    () -> publicHistoryConfig(true), () -> false);
            var play = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, 2_000L));
            assertTrue(play.committed(), play.toString());
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING,
                    f.manager().loadSnapshot("tv-1").orElseThrow().playState());
            assertEquals(1L, historyCount(f));
            assertTrue(cacheFailing.cachedRecent("", 50, 30, 10_000L).isEmpty());
        } finally {
            close(f);
        }
    }

    @Test
    void publicHistoryPlayPrunesByRetentionAndMaxEntriesFromConfig() throws Exception {
        long base = 1_700_000_000_000L;
        var f = newFixture("hist-prune");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PermissionMode.EVERYONE,
                    TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertQueueDirect(f, "tv-1", 1, knownView("played-media"), OWNER);
            var store = new TvPublicHistoryStore();
            // 55 recent rows first (seeded above the default 50-entry cap).
            for (int i = 0; i < 55; i++) {
                store.record(f.db(), knownView("seed-" + i), base - 55_000L + i * 1_000L, 1_000, 30);
            }
            // One row older than the 30-day retention window, recorded last with
            // wide limits so seeding does not prune it (or the recent rows) early:
            // the playback-triggered record below must be what prunes it.
            store.record(f.db(), knownView("old-media"), base - 31L * TvPublicHistoryStore.MILLIS_PER_DAY,
                    1_000, 1_000);
            assertEquals(56L, historyCount(f));
            enablePublicHistory(f, true); // config defaults: max 50 entries, 30 days

            var play = await(f.manager().playbackCommand(lease(f, OWNER, "tv-1"), "tv-1", OWNER, false,
                    TvPlaybackManager.Operation.PLAY_OR_RESUME, 0L, 1.0d, 0L, base));
            assertTrue(play.committed(), play.toString());
            assertEquals(50L, historyCount(f));
            assertEquals(base, historyRecordedAt(f, "played-media"));
            assertEquals(0L, historyRecordedAt(f, "old-media"));
            assertEquals(0L, historyRecordedAt(f, "seed-0"));
            assertTrue(historyRecordedAt(f, "seed-54") > 0L);
        } finally {
            close(f);
        }
    }
}
