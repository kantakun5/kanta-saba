package dev.fugu.tv.core.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvClockPongFrame;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TvSyncClockTest {
    private static final long EPOCH = 1_700_000_000_000L;

    private static TvSharedMediaView seekableMedia() {
        return new TvSharedMediaView("vid", TvMediaReference.ServiceCandidate.YOUTUBE, "t", 600L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE, false);
    }

    private static TvSharedMediaView liveMedia() {
        return new TvSharedMediaView("vid", TvMediaReference.ServiceCandidate.YOUTUBE, "t", 600L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                TvMediaReference.Seekability.NON_SEEKABLE_LIVE, true);
    }

    private static TvSharedMediaView unknownMedia() {
        return new TvSharedMediaView("v", TvMediaReference.ServiceCandidate.YOUTUBE, "t", 0L, "",
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN, false);
    }

    private static TvSharedMediaView seekableLiveHintMedia() {
        return new TvSharedMediaView("vid", TvMediaReference.ServiceCandidate.YOUTUBE, "t", 600L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE, true);
    }

    private static TvStateAnchorFrame anchor(String connectionId, String tvId, String subscribeRequestId,
            long previousSubGen, long subGen, long revision, long timeline, long queue, long seekSeq,
            TvStateAnchorFrame.PlayState state, TvSharedMediaView media, long posMs, long epochMs) {
        return new TvStateAnchorFrame(connectionId, tvId, subGen, revision, timeline, queue, seekSeq,
                "world", 0, 64, 0, TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "owner",
                TvStateAnchorFrame.PermissionMode.EVERYONE, state, media, posMs, epochMs, 1.0d, 0, 1,
                subscribeRequestId, previousSubGen);
    }

    private static TvStateAnchorFrame normal(String connectionId, String tvId, long subGen, long revision,
            long timeline, long queue, long seekSeq, TvStateAnchorFrame.PlayState state,
            TvSharedMediaView media, long posMs, long epochMs) {
        return anchor(connectionId, tvId, "", 0L, subGen, revision, timeline, queue, seekSeq, state, media,
                posMs, epochMs);
    }

    private static TvStateAnchorFrame initial(String connectionId, String tvId, String subscribeRequestId,
            long previousSubGen, long subGen, long revision, long timeline, long queue, long seekSeq,
            TvStateAnchorFrame.PlayState state, TvSharedMediaView media, long posMs, long epochMs) {
        return anchor(connectionId, tvId, subscribeRequestId, previousSubGen, subGen, revision, timeline,
                queue, seekSeq, state, media, posMs, epochMs);
    }

    private static TvSyncClock pendingClock(AtomicLong mono) {
        TvSyncClock clock = new TvSyncClock(mono::get);
        clock.registerPendingSubscribe("sub-1", "tv-A", 2L, false, 5_000L);
        return clock;
    }

    /** A clock that adopted the initial snapshot for conn-A/tv-A/subGen 3/timeline 10. */
    private static TvSyncClock subscribedClock(AtomicLong mono) {
        TvSyncClock clock = pendingClock(mono);
        clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, mono.get()), 1_000L);
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        assertTrue(clock.subscribed());
        return clock;
    }

    private static TvActionResultFrame result(String connectionId, String requestId, boolean accepted,
            TvRejectionCode code) {
        return new TvActionResultFrame(connectionId, requestId, "tv-A", 3L, 10L, 0L, 0L, accepted, code, "");
    }

    /** Establishes an offset estimate of exactly 0 at the current mono value (subscribed clock, subGen 3). */
    private static void establishZeroOffset(TvSyncClock clock, AtomicLong mono, String pingId) {
        long send = mono.get();
        clock.registerPing(pingId, 60_000L);
        mono.set(send + 200L);
        long serverEpochAtMidpoint = send + 100L;
        assertTrue(clock.observePong(new TvClockPongFrame(pingId, 3L, send, serverEpochAtMidpoint, 0L)));
        assertTrue(clock.hasOffsetEstimate());
    }

    // ---- adapted B-234a behaviour ----

    @Test
    void unboundAndStaleContextPacketsAreIgnoredWithoutResettingState() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = new TvSyncClock(mono::get);
        TvStateAnchorFrame a = normal("conn-A", "tv-A", 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT, clock.evaluate(a, 5_000L).mode());
        assertFalse(clock.isBound());

        clock = subscribedClock(mono);
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(normal("conn-B", "tv-A", 3L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(normal("conn-A", "tv-B", 3L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(normal("conn-A", "tv-A", 2L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(normal("conn-A", "tv-A", 3L, 99L, 9L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 10_000L), 0L).mode());
        assertTrue(clock.isBound());
        assertEquals("conn-A", clock.activeConnectionId());
        assertEquals("tv-A", clock.activeTvId());
        assertTrue(clock.hasAppliedInitialSnapshot());

        TvSyncClock.Result ok = clock.evaluate(normal("conn-A", "tv-A", 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L);
        assertEquals(TvSyncClock.Mode.HOLD, ok.mode());
    }

    @Test
    void confirmedDisconnectResetsEverythingAndNextSubscribeStartsAtGenerationOne() {
        AtomicLong mono = new AtomicLong(20_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.onConfirmedDisconnect();
        assertFalse(clock.isBound());
        assertFalse(clock.connectionBound());
        assertEquals(TvSyncClock.LifecycleState.IDLE_UNSUBSCRIBED, clock.lifecycleState());
        assertEquals(0L, clock.lastConfirmedSubGen());
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT,
                clock.evaluate(normal("conn-B", "tv-B", 1L, 2L, 0L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 2_000L, 20_000L), 2_000L).mode());

        clock.registerPendingSubscribe("sub-1", "tv-B", 0L, false, 5_000L);
        TvSyncClock.Result result = clock.evaluate(initial("conn-B", "tv-B", "sub-1", 0L, 1L, 1L, 0L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 2_000L, 20_000L), 2_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, result.mode());
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        assertEquals(1L, clock.activeSubscriptionGeneration());
    }

    @Test
    void staleRevisionIdempotentResendAndSameRevisionConflict() {
        AtomicLong mono = new AtomicLong(30_000L);
        TvSyncClock clock = pendingClock(mono);
        clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 5L, 10L, 0L, 7L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L);

        TvSyncClock.Result stale = clock.evaluate(normal("conn-A", "tv-A", 3L, 4L, 10L, 0L, 9L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 0L, 30_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_REVISION, stale.mode());
        assertEquals(5L, clock.lastAppliedStateRevision());
        assertEquals(7L, clock.lastExplicitSeekSeq());

        assertEquals(TvSyncClock.Mode.IDEMPOTENT_NOOP, clock.evaluate(normal("conn-A", "tv-A", 3L, 5L, 10L, 0L,
                7L, TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());

        TvSyncClock.Result conflict = clock.evaluate(normal("conn-A", "tv-A", 3L, 5L, 10L, 0L, 7L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 10_000L, 30_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.CONFLICT_RESYNC_REQUIRED, conflict.mode());
        assertEquals(5L, clock.lastAppliedStateRevision());

        TvSyncClock.Result next = clock.evaluate(normal("conn-A", "tv-A", 3L, 6L, 10L, 0L, 7L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 11_000L, 30_010L), 11_010L);
        assertEquals(TvSyncClock.Mode.HOLD, next.mode());
    }

    @Test
    void timelineProgressionAcceptedWhenRevisionAdvances() {
        AtomicLong mono = new AtomicLong(40_000L);
        TvSyncClock clock = pendingClock(mono);
        clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 5L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 40_000L), 1_000L);
        TvSyncClock.Result progressed = clock.evaluate(normal("conn-A", "tv-A", 3L, 6L, 11L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 0L, 40_000L), 0L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, progressed.mode());
        assertEquals(11L, clock.activeTimelineGeneration());
    }

    @Test
    void stoppedStatesTakePriorityOverSeekability() {
        AtomicLong mono = new AtomicLong(50_000L);
        TvSyncClock clock = pendingClock(mono);
        TvSyncClock.Result initialResult = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 1L, 10L,
                0L, 0L, TvStateAnchorFrame.PlayState.IDLE, seekableMedia(), 5_000L, 50_000L), 60_000L);
        assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, initialResult.mode());
        assertEquals(0.0d, initialResult.playbackRate(), 0.0d);
        assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, clock.evaluate(normal("conn-A", "tv-A", 3L, 2L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.BUFFERING, seekableMedia(), 5_000L, 50_000L), 60_000L).mode());
        assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, clock.evaluate(normal("conn-A", "tv-A", 3L, 3L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.ERROR, seekableMedia(), 5_000L, 50_000L), 60_000L).mode());

        TvSyncClock.Result paused = clock.evaluate(normal("conn-A", "tv-A", 3L, 4L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 50_000L), 5_100L);
        assertEquals(TvSyncClock.Mode.HOLD, paused.mode());
        assertEquals(0.0d, paused.playbackRate(), 0.0d);
        TvSyncClock.Result pausedSeek = clock.evaluate(normal("conn-A", "tv-A", 3L, 5L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 50_000L), 0L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, pausedSeek.mode());
        assertEquals(0.0d, pausedSeek.playbackRate(), 0.0d);
        assertEquals(5_000L, pausedSeek.targetPositionMs());
        TvSyncClock.Result pausedLive = clock.evaluate(normal("conn-A", "tv-A", 3L, 6L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, liveMedia(), 5_000L, 50_000L), 0L);
        assertEquals(TvSyncClock.Mode.HOLD, pausedLive.mode());
    }

    @Test
    void playingDriftBandsAndHardSeekCooldown() {
        AtomicLong mono = new AtomicLong(100_000L);
        TvSyncClock clock = pendingClock(mono);
        TvSyncClock.Result initial = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 1L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 10_000L);
        // C2 initial adoption is a discontinuity: hard seek to the anchor even at zero drift.
        assertEquals(TvSyncClock.Mode.HARD_SEEK, initial.mode());
        assertEquals(10_000L, initial.targetPositionMs());

        mono.set(102_000L);
        assertEquals(TvSyncClock.Mode.HOLD, clock.evaluate(normal("conn-A", "tv-A", 3L, 2L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 9_750L).mode());
        TvSyncClock.Result soft = clock.evaluate(normal("conn-A", "tv-A", 3L, 3L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 9_400L);
        assertEquals(TvSyncClock.Mode.SOFT_ADJUST, soft.mode());
        assertEquals(1.05d, soft.playbackRate(), 0.0d);
        TvSyncClock.Result softDown = clock.evaluate(normal("conn-A", "tv-A", 3L, 4L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 10_600L);
        assertEquals(TvSyncClock.Mode.SOFT_ADJUST, softDown.mode());
        assertEquals(0.95d, softDown.playbackRate(), 0.0d);

        TvSyncClock.Result hard = clock.evaluate(normal("conn-A", "tv-A", 3L, 5L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 8_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, hard.mode());
        assertEquals(10_000L, hard.targetPositionMs());

        mono.set(102_500L);
        assertEquals(TvSyncClock.Mode.SOFT_ADJUST, clock.evaluate(normal("conn-A", "tv-A", 3L, 6L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_500L, 102_500L), 8_000L).mode());

        mono.set(104_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, clock.evaluate(normal("conn-A", "tv-A", 3L, 7L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 12_000L, 104_000L), 8_000L).mode());

        mono.set(104_100L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, clock.evaluate(normal("conn-A", "tv-A", 3L, 8L, 10L, 0L, 1L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 12_100L, 104_100L), 8_000L).mode());
    }

    @Test
    void liveUnknownAndMissingMediaFollowTheFourStageBranch() {
        AtomicLong mono = new AtomicLong(200_000L);
        TvSyncClock clock = pendingClock(mono);
        TvSyncClock.Result live = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, liveMedia(), 10_000L, 200_000L), 0L);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, live.mode());
        assertEquals(1.0d, live.playbackRate(), 0.0d);

        // Unknown seekability with liveHint=false is not known-duration: HOLD (never LIVE_PASSTHROUGH).
        TvSyncClock.Result unk = clock.evaluate(normal("conn-A", "tv-A", 3L, 2L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, unknownMedia(), 10_000L, 200_000L), 0L);
        assertEquals(TvSyncClock.Mode.HOLD, unk.mode());

        // No media at all takes stage 1 regardless of playState.
        TvSyncClock.Result noMedia = clock.evaluate(normal("conn-A", "tv-A", 3L, 3L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, null, 10_000L, 200_000L), 0L);
        assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, noMedia.mode());
    }

    @Test
    void pingPongValidationEstimateAndRejections() {
        AtomicLong mono = new AtomicLong(EPOCH - 5_000L);
        TvSyncClock clock = subscribedClock(mono);

        long sendMono = mono.get();
        clock.registerPing("ping-1", 10_000L);
        assertEquals(1, clock.pendingPingCount());
        mono.set(sendMono + 200L);
        boolean accepted = clock.observePong(new TvClockPongFrame("ping-1", 3L, sendMono, EPOCH - 4_900L, 0L));
        assertTrue(accepted);
        assertTrue(clock.hasOffsetEstimate());
        assertEquals(0, clock.pendingPingCount());
        assertEquals(0.0d, clock.estimatedServerMinusMonoMs(), 1.0d);

        assertFalse(clock.observePong(new TvClockPongFrame("nope", 3L, sendMono, EPOCH, 0L)));
        clock.registerPing("ping-2", 10_000L);
        long send2 = mono.get();
        mono.set(send2 + 100L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-2", 99L, send2, EPOCH, 0L)));
        clock.registerPing("ping-3", 10_000L);
        long send3 = mono.get();
        mono.set(send3 + 100L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-3", 3L, send3 - 100L, EPOCH, 0L)));
        clock.registerPing("ping-4", 1_000L);
        long send4 = mono.get();
        mono.set(send4 + 1_001L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-4", 3L, send4, EPOCH, 0L)));
        clock.registerPing("ping-5", 60_000L);
        long send5 = mono.get();
        mono.set(send5 + 5_001L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-5", 3L, send5, EPOCH, 0L)));
        clock.registerPing("ping-6", 60_000L);
        long send6 = mono.get();
        mono.set(send6 + 5_000L);
        assertTrue(clock.observePong(new TvClockPongFrame("ping-6", 3L, send6, EPOCH, 0L)));
    }

    @Test
    void monoClockRetreatAndJumpResetEstimate() {
        AtomicLong mono = new AtomicLong(300_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerPing("p1", 10_000L);
        long send = mono.get();
        mono.set(send + 100L);
        assertTrue(clock.observePong(new TvClockPongFrame("p1", 3L, send, EPOCH, 0L)));
        assertTrue(clock.hasOffsetEstimate());

        clock.registerPing("p2", 120_000L);
        long send2 = mono.get();
        mono.set(send2 + 40_000L);
        assertFalse(clock.observePong(new TvClockPongFrame("p2", 3L, send2, EPOCH, 0L)));
        assertFalse(clock.hasOffsetEstimate());
    }

    @Test
    void longPlaybackGapDoesNotResetEstimate() {
        AtomicLong mono = new AtomicLong(EPOCH - 10_000L);
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "gap-ping");
        mono.addAndGet(35_000L);
        long serverNow = mono.get();
        TvSyncClock.Result result = clock.evaluate(normal("conn-A", "tv-A", 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 60_000L, serverNow), 60_000L);
        assertEquals(TvSyncClock.Mode.HOLD, result.mode());
        assertTrue(clock.hasOffsetEstimate());
    }

    @Test
    void withoutEstimateEpochAndMonoAxesAreNeverMixed() {
        AtomicLong mono = new AtomicLong(1_000L);
        TvSyncClock clock = pendingClock(mono);
        assertFalse(clock.hasOffsetEstimate());
        TvSyncClock.Result farFuture = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 1L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 50_000L, EPOCH), 50_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, farFuture.mode());
        assertEquals(50_000L, farFuture.targetPositionMs());
        assertEquals(0L, farFuture.driftMs());

        TvSyncClock.Result farPast = clock.evaluate(normal("conn-A", "tv-A", 3L, 2L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 50_000L, 1_000L), 50_000L);
        assertEquals(TvSyncClock.Mode.HOLD, farPast.mode());
        assertEquals(0L, farPast.driftMs());
    }

    @Test
    void pausedPositionStaysStillAsTimePasses() {
        AtomicLong mono = new AtomicLong(EPOCH - 10_000L);
        TvSyncClock clock = pendingClock(mono);
        TvSyncClock.Result adopted = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 1L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 10_000L, mono.get()), 10_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, adopted.mode());
        assertEquals(0.0d, adopted.playbackRate(), 0.0d);
        assertEquals(10_000L, adopted.targetPositionMs());

        establishZeroOffset(clock, mono, "paused-ping");
        mono.addAndGet(5_000L);
        long serverNow = mono.get();
        TvSyncClock.Result result = clock.evaluate(normal("conn-A", "tv-A", 3L, 2L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 10_000L, serverNow - 5_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.HOLD, result.mode());
        assertEquals(0.0d, result.playbackRate(), 0.0d);
    }

    @Test
    void tamperedPongDoesNotDestroyLegitimatePendingPing() {
        AtomicLong mono = new AtomicLong(500_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerPing("real", 60_000L);
        long send = mono.get();
        mono.set(send + 100L);
        assertFalse(clock.observePong(new TvClockPongFrame("real", 99L, send, EPOCH, 0L)));
        assertEquals(1, clock.pendingPingCount());
        assertFalse(clock.observePong(new TvClockPongFrame("real", 3L, send - 1L, EPOCH, 0L)));
        assertEquals(1, clock.pendingPingCount());
        assertTrue(clock.observePong(new TvClockPongFrame("real", 3L, send, send + 50L, 0L)));
        assertEquals(0, clock.pendingPingCount());
        assertTrue(clock.hasOffsetEstimate());
    }

    @Test
    void monoRetreatResetsEstimateAndClearsPending() {
        AtomicLong mono = new AtomicLong(600_000L);
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "retreat-p1");
        clock.registerPing("retreat-p2", 60_000L);
        long send2 = mono.get();
        mono.set(send2 - 100L);
        assertFalse(clock.observePong(new TvClockPongFrame("retreat-p2", 3L, send2, EPOCH, 0L)));
        assertFalse(clock.hasOffsetEstimate());
        assertEquals(0, clock.pendingPingCount());
    }

    @Test
    void forwardJumpWhilePongOutstandingResetsEstimate() {
        AtomicLong mono = new AtomicLong(EPOCH - 20_000L);
        TvSyncClock clock = subscribedClock(mono);
        long send0 = mono.get();
        clock.registerPing("jump-p1", 120_000L);
        mono.set(send0 + 200L);
        assertTrue(clock.observePong(new TvClockPongFrame("jump-p1", 3L, send0, send0 + 100L, 0L)));
        assertTrue(clock.hasOffsetEstimate());

        clock.registerPing("jump-p2", 120_000L);
        long send2 = mono.get();
        mono.set(send2 + 31_000L);
        assertFalse(clock.observePong(new TvClockPongFrame("jump-p2", 3L, send2, EPOCH, 0L)));
        assertFalse(clock.hasOffsetEstimate());
    }

    @Test
    void suddenOffsetJumpInPongResetsEstimate() {
        AtomicLong mono = new AtomicLong(EPOCH - 30_000L);
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "offset-p1");
        clock.registerPing("offset-p2", 60_000L);
        long send2 = mono.get();
        mono.set(send2 + 100L);
        long midpoint = send2 + 50L;
        assertFalse(clock.observePong(new TvClockPongFrame("offset-p2", 3L, send2, midpoint + 60_000L, 0L)));
        assertFalse(clock.hasOffsetEstimate());
        assertEquals(0, clock.pendingPingCount());
    }

    @Test
    void queueRevisionTrackedIndependentlyOfStateRevision() {
        AtomicLong mono = new AtomicLong(400_000L);
        TvSyncClock clock = pendingClock(mono);
        TvStateAnchorFrame a = initial("conn-A", "tv-A", "sub-1", 2L, 3L, 1L, 10L, 42L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 0L, 400_000L);
        clock.evaluate(a, 0L);
        assertEquals(42L, clock.lastQueueRevision());
        TvStateAnchorFrame resend = normal("conn-A", "tv-A", 3L, 1L, 10L, 42L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 0L, 400_000L);
        assertEquals(TvSyncClock.Mode.IDEMPOTENT_NOOP, clock.evaluate(resend, 0L).mode());
        assertEquals(42L, clock.lastQueueRevision());
        // Same state/content with a newer queue revision is a queue-only update.
        TvStateAnchorFrame queueAhead = normal("conn-A", "tv-A", 3L, 1L, 10L, 43L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 0L, 400_000L);
        assertEquals(TvSyncClock.Mode.QUEUE_ONLY_UPDATE, clock.evaluate(queueAhead, 0L).mode());
        assertEquals(43L, clock.lastQueueRevision());
        assertEquals(1L, clock.lastAppliedStateRevision());
    }

    // ---- C1-dup / C1 / C2 / C3 guards ----

    @Test
    void c1DupResendOfAdoptedInitialResponseIsIdempotentNoop() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = pendingClock(mono);
        TvStateAnchorFrame initialFrame = initial("conn-A", "tv-A", "sub-1", 2L, 3L, 5L, 10L, 3L, 2L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L);
        clock.evaluate(initialFrame, 1_000L);
        clock.registerPing("keep-me", 60_000L);

        assertEquals(TvSyncClock.Mode.IDEMPOTENT_NOOP, clock.evaluate(initialFrame, 1_000L).mode());
        assertEquals(1, clock.pendingPingCount());
        assertEquals(5L, clock.lastAppliedStateRevision());
        assertEquals(3L, clock.lastQueueRevision());

        // Any deviation from the adopted tuple is no longer the duplicate: C1 discards it while subscribed.
        TvStateAnchorFrame differentQueue = initial("conn-A", "tv-A", "sub-1", 2L, 3L, 5L, 10L, 4L, 2L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE,
                clock.evaluate(differentQueue, 1_000L).mode());
        TvStateAnchorFrame differentRequest = initial("conn-A", "tv-A", "sub-other", 2L, 3L, 5L, 10L, 3L, 2L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE,
                clock.evaluate(differentRequest, 1_000L).mode());
        assertEquals(3L, clock.lastQueueRevision());
        assertEquals(1, clock.pendingPingCount());
    }

    @Test
    void c1UncorrelatedInitialResponsesAreDiscardedInEveryState() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvStateAnchorFrame frame = initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L);
        // IDLE.
        TvSyncClock idle = new TvSyncClock(mono::get);
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, idle.evaluate(frame, 1_000L).mode());
        assertEquals(TvSyncClock.LifecycleState.IDLE_UNSUBSCRIBED, idle.lifecycleState());

        // SUBSCRIBE_PENDING mismatches: requestId / tvId / previous / generation step.
        TvSyncClock pending = pendingClock(mono);
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, pending.evaluate(
                initial("conn-A", "tv-A", "sub-WRONG", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L), 1_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, pending.evaluate(
                initial("conn-A", "tv-B", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L), 1_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, pending.evaluate(
                initial("conn-A", "tv-A", "sub-1", 1L, 2L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L), 1_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, pending.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 9L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L), 1_000L).mode());
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, pending.lifecycleState());
        assertFalse(pending.hasAppliedInitialSnapshot());

        // Bound connection mismatch while resubscribing from SUBSCRIBED.
        TvSyncClock bound = subscribedClock(mono);
        bound.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, bound.evaluate(
                initial("conn-B", "tv-A", "sub-2", 3L, 4L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L), 1_000L).mode());
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, bound.lifecycleState());
        assertEquals("tv-A", bound.activeTvId());

        // UNSUBSCRIBE_PENDING and RECONNECT_REQUIRED block late initial responses too.
        TvSyncClock unsub = subscribedClock(mono);
        unsub.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE,
                unsub.evaluate(frame, 1_000L).mode());
        assertEquals(TvSyncClock.LifecycleState.UNSUBSCRIBE_PENDING, unsub.lifecycleState());

        TvSyncClock reconnect = subscribedClock(mono);
        reconnect.enterReconnectRequired();
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE,
                reconnect.evaluate(frame, 1_000L).mode());
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, reconnect.lifecycleState());
    }

    @Test
    void c2AdoptionReplacesBaselinesUnconditionallyAndClearsPings() {
        AtomicLong mono = new AtomicLong(20_000L);
        TvSyncClock clock = pendingClock(mono);
        clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 10L, 5L, 9L, 7L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 20_000L), 1_000L);
        clock.registerPing("p1", 60_000L);
        assertEquals(1, clock.pendingPingCount());

        clock.registerPendingSubscribe("sub-2", "tv-B", 3L, true, 5_000L);
        // Frozen prior subscription: ordinary tv-A anchors are blocked by C3 while pending.
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 11L, 5L, 9L, 7L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 2_000L, 20_000L), 2_000L).mode());
        assertEquals("tv-A", clock.activeTvId());

        TvSyncClock.Result adopted = clock.evaluate(initial("conn-A", "tv-B", "sub-2", 3L, 4L, 2L, 1L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 500L, 20_000L), 500L);
        assertEquals(TvSyncClock.Mode.HOLD, adopted.mode());
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        assertTrue(clock.subscribed());
        assertEquals("tv-B", clock.activeTvId());
        assertTrue(clock.activeWatchAlong());
        assertEquals(4L, clock.activeSubscriptionGeneration());
        assertEquals(4L, clock.lastConfirmedSubGen());
        assertEquals(1L, clock.activeTimelineGeneration());
        assertEquals(2L, clock.lastAppliedStateRevision());
        assertEquals(0L, clock.lastQueueRevision());
        assertEquals(0L, clock.lastExplicitSeekSeq());
        assertEquals(0, clock.pendingPingCount());
        assertTrue(clock.hasAppliedInitialSnapshot());
    }

    @Test
    void c3OrdinaryAnchorsAreBlockedInEveryNonSubscribedState() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvStateAnchorFrame frame = normal("conn-A", "tv-A", 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT,
                new TvSyncClock(mono::get).evaluate(frame, 1_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT,
                pendingClock(mono).evaluate(frame, 1_000L).mode());

        TvSyncClock resubscribing = subscribedClock(mono);
        resubscribing.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT,
                resubscribing.evaluate(frame, 1_000L).mode());

        TvSyncClock unsubscribing = subscribedClock(mono);
        unsubscribing.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT,
                unsubscribing.evaluate(frame, 1_000L).mode());

        TvSyncClock reconnect = subscribedClock(mono);
        reconnect.enterReconnectRequired();
        assertEquals(TvSyncClock.Mode.IGNORE_AWAITING_INITIAL_SNAPSHOT,
                reconnect.evaluate(frame, 1_000L).mode());
    }

    @Test
    void c5ToC11ExclusiveDecisionRows() {
        AtomicLong mono = new AtomicLong(30_000L);
        TvSyncClock clock = pendingClock(mono);
        clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 5L, 10L, 10L, 3L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L);
        TvStateContentKey adoptedKey = clock.lastAppliedContentKey();

        // C5: stale state revision, even with a queue revision far ahead.
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_REVISION, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 4L, 10L, 99L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(10L, clock.lastQueueRevision());

        // C6: same versions, different content.
        assertEquals(TvSyncClock.Mode.CONFLICT_RESYNC_REQUIRED, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 5L, 10L, 10L, 3L,
                        TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());

        // C7: identical content, queue equal or regressed.
        assertEquals(TvSyncClock.Mode.IDEMPOTENT_NOOP, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 5L, 10L, 10L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(TvSyncClock.Mode.IDEMPOTENT_NOOP, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 5L, 10L, 9L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());

        // C8: queue-only advance touches nothing but lastQueueRevision.
        assertEquals(TvSyncClock.Mode.QUEUE_ONLY_UPDATE, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 5L, 10L, 11L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(11L, clock.lastQueueRevision());
        assertEquals(5L, clock.lastAppliedStateRevision());
        assertEquals(3L, clock.lastExplicitSeekSeq());
        assertEquals(adoptedKey, clock.lastAppliedContentKey());

        // C9: newer state with an older queue revision mixed in.
        assertEquals(TvSyncClock.Mode.CONFLICT_RESYNC_REQUIRED, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 6L, 10L, 10L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(5L, clock.lastAppliedStateRevision());

        // C10: timeline advanced without consistent state/queue advance.
        assertEquals(TvSyncClock.Mode.CONFLICT_RESYNC_REQUIRED, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 5L, 11L, 11L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(TvSyncClock.Mode.CONFLICT_RESYNC_REQUIRED, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 6L, 11L, 10L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(10L, clock.activeTimelineGeneration());

        // C11 same-timeline advance, then C11 timeline advance.
        assertEquals(TvSyncClock.Mode.HOLD, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 6L, 10L, 11L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(6L, clock.lastAppliedStateRevision());
        assertEquals(TvSyncClock.Mode.HARD_SEEK, clock.evaluate(
                normal("conn-A", "tv-A", 3L, 7L, 11L, 11L, 3L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L), 10_000L).mode());
        assertEquals(11L, clock.activeTimelineGeneration());
        assertEquals(7L, clock.lastAppliedStateRevision());
    }

    // ---- C2/C11 symmetric four-stage branches ----

    @Test
    void c2InitialAdoptionFourStageBranches() {
        AtomicLong mono = new AtomicLong(10_000L);
        // Stage 1: IDLE / BUFFERING / ERROR / null media.
        for (TvStateAnchorFrame.PlayState state : new TvStateAnchorFrame.PlayState[] {
                TvStateAnchorFrame.PlayState.IDLE, TvStateAnchorFrame.PlayState.BUFFERING,
                TvStateAnchorFrame.PlayState.ERROR}) {
            TvSyncClock clock = pendingClock(mono);
            TvSyncClock.Result r = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                    state, seekableMedia(), 1_000L, 10_000L), 9_000L);
            assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, r.mode(), state.name());
            assertEquals(0.0d, r.playbackRate(), 0.0d);
            assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        }
        TvSyncClock nullMedia = pendingClock(mono);
        assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, nullMedia.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, null, 1_000L, 10_000L), 9_000L).mode());

        // Stage 2 (PAUSED): known-duration discontinuous adoption seeks; others never seek.
        TvSyncClock pausedKnown = pendingClock(mono);
        TvSyncClock.Result pausedResult = pausedKnown.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 10_000L), 5_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, pausedResult.mode());
        assertEquals(0.0d, pausedResult.playbackRate(), 0.0d);
        assertEquals(5_000L, pausedResult.targetPositionMs());
        for (TvSharedMediaView media : new TvSharedMediaView[] {liveMedia(), unknownMedia(),
                seekableLiveHintMedia()}) {
            TvSyncClock clock = pendingClock(mono);
            TvSyncClock.Result r = clock.evaluate(initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                    TvStateAnchorFrame.PlayState.PAUSED, media, 5_000L, 10_000L), 0L);
            assertEquals(TvSyncClock.Mode.HOLD, r.mode());
            assertEquals(0.0d, r.playbackRate(), 0.0d);
        }

        // Stage 3 (PLAYING, not known-duration): liveHint decides LIVE_PASSTHROUGH vs HOLD.
        TvSyncClock live = pendingClock(mono);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, live.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, liveMedia(), 5_000L, 10_000L), 0L).mode());
        TvSyncClock liveHintSeekable = pendingClock(mono);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, liveHintSeekable.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableLiveHintMedia(), 5_000L, 10_000L),
                0L).mode());
        TvSyncClock unknown = pendingClock(mono);
        assertEquals(TvSyncClock.Mode.HOLD, unknown.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, unknownMedia(), 5_000L, 10_000L), 0L).mode());

        // Stage 4 (PLAYING, known): fresh adoption is a discontinuity -> HARD_SEEK.
        TvSyncClock known = pendingClock(mono);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, known.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 0L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());

        // Resubscribe with the same media: no discontinuity, drift bands decide.
        TvSyncClock resub = subscribedClock(mono);
        resub.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        assertEquals(TvSyncClock.Mode.HOLD, resub.evaluate(
                initial("conn-A", "tv-A", "sub-2", 3L, 4L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        TvSyncClock resubPaused = subscribedClock(mono);
        resubPaused.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        assertEquals(TvSyncClock.Mode.HOLD, resubPaused.evaluate(
                initial("conn-A", "tv-A", "sub-2", 3L, 4L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        TvSyncClock resubPausedDrift = subscribedClock(mono);
        resubPausedDrift.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        TvSyncClock.Result driftResult = resubPausedDrift.evaluate(
                initial("conn-A", "tv-A", "sub-2", 3L, 4L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 10_000L), 0L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, driftResult.mode());
        assertEquals(0.0d, driftResult.playbackRate(), 0.0d);
    }

    @Test
    void c11FourStageBranchesAreSymmetricAndNeverSeekOnGenerationAlone() {
        AtomicLong mono = new AtomicLong(10_000L);
        // PAUSED: timeline/explicit discontinuity seeks only known-duration media; else always HOLD.
        TvSyncClock pausedTimeline = subscribedClock(mono);
        TvSyncClock.Result pausedSeek = pausedTimeline.evaluate(normal("conn-A", "tv-A", 3L, 1L, 11L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 1_000L, 10_000L), 1_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, pausedSeek.mode());
        assertEquals(0.0d, pausedSeek.playbackRate(), 0.0d);
        TvSyncClock pausedExplicit = subscribedClock(mono);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, pausedExplicit.evaluate(normal("conn-A", "tv-A", 3L, 1L, 10L,
                0L, 1L, TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 1_000L, 10_000L), 1_000L).mode());
        for (TvSharedMediaView media : new TvSharedMediaView[] {liveMedia(), unknownMedia(),
                seekableLiveHintMedia()}) {
            TvSyncClock clock = subscribedClock(mono);
            TvSyncClock.Result r = clock.evaluate(normal("conn-A", "tv-A", 3L, 1L, 11L, 0L, 5L,
                    TvStateAnchorFrame.PlayState.PAUSED, media, 1_000L, 10_000L), 0L);
            assertEquals(TvSyncClock.Mode.HOLD, r.mode(), "PAUSED must never SOFT/LIVE");
            assertEquals(0.0d, r.playbackRate(), 0.0d);
        }

        // PLAYING not known-duration: generation advance alone never seeks.
        TvSyncClock unknownTimeline = subscribedClock(mono);
        assertEquals(TvSyncClock.Mode.HOLD, unknownTimeline.evaluate(normal("conn-A", "tv-A", 3L, 1L, 11L, 0L,
                0L, TvStateAnchorFrame.PlayState.PLAYING, unknownMedia(), 1_000L, 10_000L), 0L).mode());
        TvSyncClock liveHintTimeline = subscribedClock(mono);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, liveHintTimeline.evaluate(
                normal("conn-A", "tv-A", 3L, 1L, 11L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableLiveHintMedia(), 1_000L, 10_000L), 0L).mode());
        TvSyncClock liveTimeline = subscribedClock(mono);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, liveTimeline.evaluate(
                normal("conn-A", "tv-A", 3L, 1L, 11L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, liveMedia(), 1_000L, 10_000L), 0L).mode());

        // Stage 1 wins over generation advance.
        TvSyncClock nullMedia = subscribedClock(mono);
        assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, nullMedia.evaluate(normal("conn-A", "tv-A", 3L, 1L, 11L,
                0L, 0L, TvStateAnchorFrame.PlayState.PLAYING, null, 1_000L, 10_000L), 0L).mode());
        for (TvStateAnchorFrame.PlayState state : new TvStateAnchorFrame.PlayState[] {
                TvStateAnchorFrame.PlayState.IDLE, TvStateAnchorFrame.PlayState.BUFFERING,
                TvStateAnchorFrame.PlayState.ERROR}) {
            TvSyncClock clock = subscribedClock(mono);
            assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, clock.evaluate(normal("conn-A", "tv-A", 3L, 1L, 11L,
                    0L, 0L, state, seekableMedia(), 1_000L, 10_000L), 0L).mode(), state.name());
        }
    }

    // ---- lifecycle timeout / reconnect / disconnect ----

    @Test
    void pollLifecycleTimeoutExpiresPendingSubscribeAtDeadline() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = pendingClock(mono);
        assertFalse(clock.pollLifecycleTimeout(14_999L));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, clock.lifecycleState());
        assertTrue(clock.pollLifecycleTimeout(15_000L));
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState());
        assertFalse(clock.subscribed());
        assertEquals(null, clock.activeTvId());
        assertFalse(clock.hasPendingSubscribe());
    }

    @Test
    void pollLifecycleTimeoutUsesDefaultFiveSecondsAndValidatesRange() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = new TvSyncClock(mono::get);
        clock.registerPendingSubscribe("sub-1", "tv-A", 0L, false);
        assertFalse(clock.pollLifecycleTimeout(14_999L));
        assertTrue(clock.pollLifecycleTimeout(15_000L));

        TvSyncClock validating = new TvSyncClock(mono::get);
        assertThrows(IllegalArgumentException.class,
                () -> validating.registerPendingSubscribe("s", "tv", 0L, false, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> validating.registerPendingSubscribe("s", "tv", 0L, false, 999L));
        assertThrows(IllegalArgumentException.class,
                () -> validating.registerPendingSubscribe("s", "tv", 0L, false, 30_001L));
        assertThrows(IllegalArgumentException.class,
                () -> validating.registerPendingSubscribe("s", "tv", 0L, false, -5L));
        validating.registerPendingSubscribe("s", "tv", 0L, false, 1_000L);

        TvSyncClock validatingMax = new TvSyncClock(mono::get);
        validatingMax.registerPendingSubscribe("s", "tv", 0L, false, 30_000L);
        assertFalse(validatingMax.pollLifecycleTimeout(mono.get() + 29_999L));
    }

    @Test
    void pollLifecycleTimeoutDetectsMonoRetreatWhilePending() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = pendingClock(mono);
        assertTrue(clock.pollLifecycleTimeout(9_999L));
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState());
    }

    @Test
    void subscribePendingTimeoutFromSubscribedPreservesConnectionBindingOnly() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "to-ping");
        clock.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        long deadline = mono.get() + 5_000L;
        assertTrue(clock.pollLifecycleTimeout(deadline));
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState());
        assertTrue(clock.connectionBound());
        assertEquals("conn-A", clock.activeConnectionId());
        assertEquals(3L, clock.lastConfirmedSubGen());
        assertFalse(clock.subscribed());
        assertEquals(null, clock.activeTvId());
        assertEquals(0L, clock.activeSubscriptionGeneration());
        assertEquals(0, clock.pendingPingCount());
        assertEquals(-1L, clock.lastAppliedStateRevision());
        assertEquals(-1L, clock.lastQueueRevision());
        assertEquals(-1L, clock.lastExplicitSeekSeq());
        assertEquals(0L, clock.activeTimelineGeneration());
        assertTrue(clock.hasOffsetEstimate(), "offset estimate is connection-scoped and survives");
    }

    @Test
    void unsubscribePendingTimeoutEntersReconnectRequired() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        assertFalse(clock.pollLifecycleTimeout(mono.get() + 4_999L));
        assertTrue(clock.pollLifecycleTimeout(mono.get() + 5_000L));
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState());
        assertFalse(clock.subscribed());
        assertEquals(3L, clock.lastConfirmedSubGen());
    }

    @Test
    void enterReconnectRequiredClearsSubscriptionButNotConnection() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "rc-ping");
        clock.registerPing("rc-ping-2", 60_000L);
        clock.registerSentOperation("op-1");
        clock.enterReconnectRequired();
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState());
        assertFalse(clock.subscribed());
        assertFalse(clock.hasAppliedInitialSnapshot());
        assertEquals(null, clock.activeTvId());
        assertFalse(clock.activeWatchAlong());
        assertEquals(0L, clock.activeSubscriptionGeneration());
        assertEquals(0, clock.pendingPingCount());
        assertFalse(clock.hasSentOperation("op-1"));
        assertEquals(-1L, clock.lastAppliedStateRevision());
        assertEquals(null, clock.lastAppliedContentKey());
        assertTrue(clock.connectionBound());
        assertEquals("conn-A", clock.activeConnectionId());
        assertEquals(3L, clock.lastConfirmedSubGen());
        assertTrue(clock.hasOffsetEstimate());
        // Nothing applies until a real disconnect resets the connection.
        assertEquals(TvSyncClock.Mode.IGNORE_UNCORRELATED_SUBSCRIBE_RESPONSE, clock.evaluate(
                initial("conn-A", "tv-A", "sub-1", 2L, 3L, 9L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, mono.get()), 1_000L).mode());
    }

    @Test
    void pendingRegistrationStateGuards() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        assertThrows(IllegalStateException.class,
                () -> clock.registerPendingSubscribe("sub-9", "tv-A", 3L, false, 5_000L));
        assertThrows(IllegalStateException.class,
                () -> clock.registerPendingUnsubscribe("unsub-2", "tv-A", 3L, 5_000L));

        TvSyncClock pending = pendingClock(mono);
        assertThrows(IllegalStateException.class,
                () -> pending.registerPendingSubscribe("sub-2", "tv-A", 2L, false, 5_000L));
        assertThrows(IllegalStateException.class,
                () -> pending.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L));

        TvSyncClock idle = new TvSyncClock(mono::get);
        assertThrows(IllegalStateException.class,
                () -> idle.registerPendingUnsubscribe("unsub-1", "tv-A", 1L, 5_000L));

        TvSyncClock reconnect = subscribedClock(mono);
        reconnect.enterReconnectRequired();
        assertThrows(IllegalStateException.class,
                () -> reconnect.registerPendingSubscribe("sub-9", "tv-A", 3L, false, 5_000L));
    }

    // ---- ping gating ----

    @Test
    void registerAndObservePingRequireSubscribedLifecycle() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvClockPongFrame pong = new TvClockPongFrame("p1", 3L, 10_000L, EPOCH, 0L);

        TvSyncClock idle = new TvSyncClock(mono::get);
        assertThrows(IllegalStateException.class, () -> idle.registerPing("p1", 1_000L));
        assertFalse(idle.observePong(pong));

        TvSyncClock pending = pendingClock(mono);
        assertThrows(IllegalStateException.class, () -> pending.registerPing("p1", 1_000L));
        assertFalse(pending.observePong(pong));

        TvSyncClock clock = subscribedClock(mono);
        clock.registerPing("p1", 60_000L);
        long send = mono.get();
        mono.set(send + 100L);
        clock.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        assertThrows(IllegalStateException.class, () -> clock.registerPing("p2", 1_000L));
        assertFalse(clock.observePong(new TvClockPongFrame("p1", 3L, send, send + 50L, 0L)));
        assertEquals(1, clock.pendingPingCount());

        TvSyncClock reconnect = subscribedClock(mono);
        reconnect.enterReconnectRequired();
        assertThrows(IllegalStateException.class, () -> reconnect.registerPing("p1", 1_000L));
        assertFalse(reconnect.observePong(pong));
    }

    // ---- TvActionResultFrame dispatch table ----

    @Test
    void actionResultIgnoredForUncorrelatedFramesAndTerminalStates() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock idle = new TvSyncClock(mono::get);
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                idle.onActionResult(result("conn-A", "op-1", true, null)));
        assertEquals(TvSyncClock.LifecycleState.IDLE_UNSUBSCRIBED, idle.lifecycleState());

        TvSyncClock clock = subscribedClock(mono);
        clock.registerSentOperation("op-1");
        // Unknown requestId (not in the sent-operation ledger).
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                clock.onActionResult(result("conn-A", "op-unknown", true, null)));
        // Connection mismatch.
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                clock.onActionResult(result("conn-B", "op-1", true, null)));
        assertTrue(clock.hasSentOperation("op-1"), "uncorrelated frames consume nothing");
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());

        clock.enterReconnectRequired();
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                clock.onActionResult(result("conn-A", "op-1", false,
                        TvRejectionCode.STALE_SUBSCRIPTION_GENERATION)));
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState());
    }

    @Test
    void actionResultSubscribedAcceptedAndOrdinaryRejectionsKeepSubscription() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerSentOperation("op-1");
        assertEquals(TvSyncClock.ActionResultDisposition.OPERATION_ACCEPTED,
                clock.onActionResult(result("conn-A", "op-1", true, null)));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        assertFalse(clock.hasSentOperation("op-1"), "correlated result consumes the ledger entry");
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                clock.onActionResult(result("conn-A", "op-1", true, null)));

        TvRejectionCode[] stay = {
                TvRejectionCode.INVALID_FRAME, TvRejectionCode.UNSUPPORTED_VERSION,
                TvRejectionCode.FRAME_TOO_LARGE, TvRejectionCode.STALE_TIMELINE_GENERATION,
                TvRejectionCode.STALE_STATE_REVISION, TvRejectionCode.STALE_QUEUE_REVISION,
                TvRejectionCode.REMOTE_WATCH_ALONG_READ_ONLY, TvRejectionCode.PERMISSION_DENIED,
                TvRejectionCode.OUT_OF_RANGE, TvRejectionCode.UNSUPPORTED_COMMAND,
                TvRejectionCode.UNAPPROVED_LOCAL_MEDIA, TvRejectionCode.INVALID_PLAYBACK_STATE,
                TvRejectionCode.QUEUE_EMPTY_OR_BOUNDARY, TvRejectionCode.ACTOR_SESSION_INVALIDATED,
                TvRejectionCode.PURCHASE_WIRE_DISABLED_IN_WAVE2A, TvRejectionCode.RATE_LIMITED};
        for (TvRejectionCode code : stay) {
            TvSyncClock c = subscribedClock(mono);
            c.registerSentOperation("op-1");
            assertEquals(TvSyncClock.ActionResultDisposition.OPERATION_REJECTED_STAY_SUBSCRIBED,
                    c.onActionResult(result("conn-A", "op-1", false, code)), code.name());
            assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, c.lifecycleState(), code.name());
            assertTrue(c.subscribed(), code.name());
            assertEquals(3L, c.activeSubscriptionGeneration(), code.name());
            assertEquals("tv-A", c.activeTvId(), code.name());
        }
    }

    @Test
    void actionResultSubscribedForcedCodesEnterReconnectRequired() {
        AtomicLong mono = new AtomicLong(10_000L);
        for (TvRejectionCode code : new TvRejectionCode[] {
                TvRejectionCode.STALE_SUBSCRIPTION_GENERATION,
                TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED,
                TvRejectionCode.TV_NOT_ACTIVE}) {
            TvSyncClock clock = subscribedClock(mono);
            clock.registerSentOperation("op-1");
            assertEquals(TvSyncClock.ActionResultDisposition.RECONNECT_REQUIRED,
                    clock.onActionResult(result("conn-A", "op-1", false, code)), code.name());
            assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState(), code.name());
            assertFalse(clock.subscribed(), code.name());
        }
    }

    @Test
    void actionResultResyncResubscribeEntersSubscribePendingAwaitingRegistration() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerSentOperation("op-1");
        assertEquals(TvSyncClock.ActionResultDisposition.RESUBSCRIBE_REQUIRED, clock.onActionResult(
                result("conn-A", "op-1", false, TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED)));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, clock.lifecycleState());
        assertTrue(clock.hasPendingSubscribe());
        assertTrue(clock.subscribed(), "prior subscription stays frozen while resubscribe is pending");
        // No deadline exists until the caller registers the issued subscribe.
        assertFalse(clock.pollLifecycleTimeout(mono.get() + 60_000L));

        clock.registerPendingSubscribe("sub-new", "tv-A", 3L, false, 5_000L);
        TvSyncClock.Result adopted = clock.evaluate(initial("conn-A", "tv-A", "sub-new", 3L, 4L, 1L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, mono.get()), 1_000L);
        assertEquals(TvSyncClock.Mode.HOLD, adopted.mode());
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        assertEquals(4L, clock.activeSubscriptionGeneration());
        assertEquals(4L, clock.lastConfirmedSubGen());
    }

    @Test
    void actionResultResyncResubscribeWithInlineRegistration() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        clock.registerSentOperation("op-1");
        assertEquals(TvSyncClock.ActionResultDisposition.RESUBSCRIBE_REQUIRED, clock.onActionResult(
                result("conn-A", "op-1", false, TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED), "sub-new", 5_000L));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, clock.lifecycleState());
        assertEquals(TvSyncClock.Mode.HOLD, clock.evaluate(
                initial("conn-A", "tv-A", "sub-new", 3L, 4L, 1L, 10L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, mono.get()), 1_000L).mode());
        assertEquals(4L, clock.activeSubscriptionGeneration());
    }

    @Test
    void actionResultSubscribePendingRejectionRestoresPriorOrReconnects() {
        AtomicLong mono = new AtomicLong(10_000L);
        // From IDLE: every code except SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED restores IDLE (19 codes).
        for (TvRejectionCode code : TvRejectionCode.values()) {
            TvSyncClock clock = pendingClock(mono);
            TvSyncClock.ActionResultDisposition disposition =
                    clock.onActionResult(result("conn-A", "sub-1", false, code));
            if (code == TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED) {
                assertEquals(TvSyncClock.ActionResultDisposition.RECONNECT_REQUIRED, disposition, code.name());
                assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, clock.lifecycleState(), code.name());
            } else {
                assertEquals(TvSyncClock.ActionResultDisposition.SUBSCRIBE_REJECTED_RESTORED_PRIOR,
                        disposition, code.name());
                assertEquals(TvSyncClock.LifecycleState.IDLE_UNSUBSCRIBED, clock.lifecycleState(), code.name());
                assertFalse(clock.hasPendingSubscribe(), code.name());
                assertFalse(clock.subscribed(), code.name());
            }
        }

        // From SUBSCRIBED: the frozen prior subscription is restored intact.
        TvSyncClock clock = subscribedClock(mono);
        clock.registerPendingSubscribe("sub-2", "tv-B", 3L, true, 5_000L);
        assertEquals(TvSyncClock.ActionResultDisposition.SUBSCRIBE_REJECTED_RESTORED_PRIOR,
                clock.onActionResult(result("conn-A", "sub-2", false, TvRejectionCode.PERMISSION_DENIED)));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBED, clock.lifecycleState());
        assertTrue(clock.subscribed());
        assertEquals("tv-A", clock.activeTvId());
        assertFalse(clock.activeWatchAlong());
        assertEquals(3L, clock.activeSubscriptionGeneration());
        assertTrue(clock.hasAppliedInitialSnapshot());

        // Accepted results are bogus for Subscribe (initial FTV1 answers it): discarded unchanged.
        TvSyncClock pending = pendingClock(mono);
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                pending.onActionResult(result("conn-A", "sub-1", true, null)));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, pending.lifecycleState());
        assertTrue(pending.hasPendingSubscribe());
        // Uncorrelated rejection also changes nothing.
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                pending.onActionResult(result("conn-A", "sub-other", false, TvRejectionCode.TV_NOT_ACTIVE)));
        assertEquals(TvSyncClock.LifecycleState.SUBSCRIBE_PENDING, pending.lifecycleState());
        // The deadline still governs the abandoned pending subscribe.
        assertTrue(pending.pollLifecycleTimeout(mono.get() + 5_000L));
        assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, pending.lifecycleState());
    }

    @Test
    void actionResultUnsubscribePendingConfirmedOrReconnects() {
        AtomicLong mono = new AtomicLong(10_000L);
        // Confirmed: full subscription clear, connection binding + offset retained.
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "unsub-ping");
        clock.registerPing("unsub-ping-2", 60_000L);
        clock.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        // Uncorrelated frames change nothing while pending.
        assertEquals(TvSyncClock.ActionResultDisposition.IGNORED,
                clock.onActionResult(result("conn-A", "unsub-other", true, null)));
        assertEquals(TvSyncClock.LifecycleState.UNSUBSCRIBE_PENDING, clock.lifecycleState());

        assertEquals(TvSyncClock.ActionResultDisposition.UNSUBSCRIBE_CONFIRMED,
                clock.onActionResult(result("conn-A", "unsub-1", true, null)));
        assertEquals(TvSyncClock.LifecycleState.IDLE_UNSUBSCRIBED, clock.lifecycleState());
        assertFalse(clock.subscribed());
        assertEquals(null, clock.activeTvId());
        assertEquals(0L, clock.activeSubscriptionGeneration());
        assertFalse(clock.hasAppliedInitialSnapshot());
        assertEquals(-1L, clock.lastAppliedStateRevision());
        assertEquals(-1L, clock.lastQueueRevision());
        assertEquals(-1L, clock.lastExplicitSeekSeq());
        assertEquals(0L, clock.activeTimelineGeneration());
        assertEquals(0, clock.pendingPingCount());
        assertEquals(3L, clock.lastConfirmedSubGen());
        assertTrue(clock.connectionBound());
        assertEquals("conn-A", clock.activeConnectionId());
        assertTrue(clock.hasOffsetEstimate());

        // The next subscribe must continue from the retained generation.
        clock.registerPendingSubscribe("sub-next", "tv-A", 3L, false, 5_000L);
        clock.evaluate(initial("conn-A", "tv-A", "sub-next", 3L, 4L, 0L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, mono.get()), 1_000L);
        assertEquals(4L, clock.activeSubscriptionGeneration());

        // Any correlated rejection while unsubscribe-pending is indeterminate -> reconnect.
        for (TvRejectionCode code : new TvRejectionCode[] {
                TvRejectionCode.STALE_SUBSCRIPTION_GENERATION,
                TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED,
                TvRejectionCode.RATE_LIMITED, TvRejectionCode.PERMISSION_DENIED}) {
            TvSyncClock c = subscribedClock(mono);
            c.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
            assertEquals(TvSyncClock.ActionResultDisposition.RECONNECT_REQUIRED,
                    c.onActionResult(result("conn-A", "unsub-1", false, code)), code.name());
            assertEquals(TvSyncClock.LifecycleState.RECONNECT_REQUIRED, c.lifecycleState(), code.name());
        }
    }

    @Test
    void onConfirmedUnsubscribeDirectCallRequiresMatchingPending() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = subscribedClock(mono);
        assertThrows(IllegalStateException.class, () -> clock.onConfirmedUnsubscribe("unsub-1"));
        clock.registerPendingUnsubscribe("unsub-1", "tv-A", 3L, 5_000L);
        assertThrows(IllegalStateException.class, () -> clock.onConfirmedUnsubscribe("wrong"));
        assertThrows(IllegalStateException.class, () -> clock.onConfirmedUnsubscribe(null));
        assertEquals(TvSyncClock.LifecycleState.UNSUBSCRIBE_PENDING, clock.lifecycleState());
        clock.onConfirmedUnsubscribe("unsub-1");
        assertEquals(TvSyncClock.LifecycleState.IDLE_UNSUBSCRIBED, clock.lifecycleState());
        assertEquals(3L, clock.lastConfirmedSubGen());
    }

    // ---- B-234a P2 regression 1: mono retreat / C2 hard-seek tracking ----

    @Test
    void monoRetreatDuringEvaluateClearsHardSeekTracking() {
        AtomicLong mono = new AtomicLong(700_000L);
        TvSyncClock clock = subscribedClock(mono);
        establishZeroOffset(clock, mono, "eval-retreat-p1");
        mono.set(702_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, clock.evaluate(normal("conn-A", "tv-A", 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 702_000L), 8_000L).mode());
        // Mono clock retreats: tracking is dropped, so the next large drift hard-seeks
        // immediately instead of being soft-adjusted inside the old cooldown window.
        mono.set(701_000L);
        TvSyncClock.Result afterRetreat = clock.evaluate(normal("conn-A", "tv-A", 3L, 2L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 11_000L, 701_000L), 8_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, afterRetreat.mode());
        assertEquals(11_000L, afterRetreat.targetPositionMs());
        assertFalse(clock.hasOffsetEstimate());
    }

    @Test
    void c2AdoptionClearsHardSeekCooldownAndPendingPings() {
        AtomicLong mono = new AtomicLong(800_000L);
        TvSyncClock clock = subscribedClock(mono);
        mono.set(820_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, clock.evaluate(normal("conn-A", "tv-A", 3L, 1L, 10L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 820_000L), 8_000L).mode());
        clock.registerPing("c2-ping", 60_000L);
        clock.registerPendingSubscribe("sub-2", "tv-A", 3L, false, 5_000L);
        mono.set(820_100L);
        TvSyncClock.Result adopted = clock.evaluate(initial("conn-A", "tv-A", "sub-2", 3L, 4L, 2L, 10L, 0L,
                0L, TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 20_000L, 820_100L), 17_900L);
        // Large drift on adoption hard-seeks despite the just-used cooldown, because C2 cleared it.
        assertEquals(TvSyncClock.Mode.HARD_SEEK, adopted.mode());
        assertEquals(0, clock.pendingPingCount());
    }

    // ---- typed content key / known-duration condition ----

    @Test
    void stateContentKeyIsTypedAndExcludesViewerAndQueueCounts() {
        TvStateAnchorFrame a = normal("conn-A", "tv-A", 3L, 5L, 10L, 7L, 3L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 10_000L);
        TvStateAnchorFrame sameContentMoreViewers = new TvStateAnchorFrame("conn-A", "tv-A", 3L, 5L, 10L, 7L,
                3L, "world", 0, 64, 0, TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "owner",
                TvStateAnchorFrame.PermissionMode.EVERYONE, TvStateAnchorFrame.PlayState.PLAYING,
                seekableMedia(), 1_000L, 10_000L, 1.0d, 99, 42, "", 0L);
        assertEquals(TvStateContentKey.fromAnchor(a), TvStateContentKey.fromAnchor(sameContentMoreViewers));

        TvStateAnchorFrame liveHintFlip = normal("conn-A", "tv-A", 3L, 5L, 10L, 7L, 3L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableLiveHintMedia(), 1_000L, 10_000L);
        assertFalse(TvStateContentKey.fromAnchor(a).equals(TvStateContentKey.fromAnchor(liveHintFlip)));

        TvStateAnchorFrame queueOnlyMode = new TvStateAnchorFrame("conn-A", "tv-A", 3L, 5L, 10L, 7L, 3L,
                "world", 0, 64, 0, TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "owner",
                TvStateAnchorFrame.PermissionMode.QUEUE_ONLY, TvStateAnchorFrame.PlayState.PLAYING,
                seekableMedia(), 1_000L, 10_000L, 1.0d, 0, 1, "", 0L);
        assertFalse(TvStateContentKey.fromAnchor(a).equals(TvStateContentKey.fromAnchor(queueOnlyMode)));

        TvStateAnchorFrame noMedia = normal("conn-A", "tv-A", 3L, 5L, 10L, 7L, 3L,
                TvStateAnchorFrame.PlayState.IDLE, null, 0L, 10_000L);
        assertEquals(null, TvStateContentKey.fromAnchor(noMedia).currentMedia());
        assertEquals(TvStateAnchorFrame.PlayState.PLAYING, TvStateContentKey.fromAnchor(a).playState());
        assertEquals("vid", TvStateContentKey.fromAnchor(a).currentMedia().normalizedId());
        assertFalse(TvStateContentKey.fromAnchor(a).currentMedia().liveHint());
    }

    @Test
    void knownDurationSeekableNonLiveCondition() {
        assertFalse(TvSyncClock.isKnownDurationSeekableNonLive(null));
        assertTrue(TvSyncClock.isKnownDurationSeekableNonLive(seekableMedia()));
        assertFalse(TvSyncClock.isKnownDurationSeekableNonLive(unknownMedia()));
        assertFalse(TvSyncClock.isKnownDurationSeekableNonLive(liveMedia()));
        assertFalse(TvSyncClock.isKnownDurationSeekableNonLive(seekableLiveHintMedia()));
        TvSharedMediaView zeroDuration = new TvSharedMediaView("v",
                TvMediaReference.ServiceCandidate.YOUTUBE, "t", 0L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE, false);
        assertFalse(TvSyncClock.isKnownDurationSeekableNonLive(zeroDuration));
    }
}
