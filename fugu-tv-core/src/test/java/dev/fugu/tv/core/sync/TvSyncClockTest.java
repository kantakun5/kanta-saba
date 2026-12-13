package dev.fugu.tv.core.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvClockPongFrame;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TvSyncClockTest {
    private static final long EPOCH = 1_700_000_000_000L;

    private static TvSharedMediaView seekableMedia() {
        return new TvSharedMediaView("vid", TvMediaReference.ServiceCandidate.YOUTUBE, "t", 600L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE);
    }

    private static TvSharedMediaView liveMedia() {
        return new TvSharedMediaView("vid", TvMediaReference.ServiceCandidate.YOUTUBE, "t", 600L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.NON_SEEKABLE_LIVE);
    }

    private static TvStateAnchorFrame anchor(String connectionId, String tvId, long subGen, long revision,
            long timeline, long seekSeq, TvStateAnchorFrame.PlayState state, TvSharedMediaView media,
            long posMs, long epochMs) {
        return new TvStateAnchorFrame(connectionId, tvId, subGen, revision, timeline, 0L, seekSeq, "world",
                0, 64, 0, TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "owner",
                TvStateAnchorFrame.PermissionMode.PUBLIC, state, media, posMs, epochMs, 1.0d, 0, 1);
    }

    private static TvSyncClock boundClock(AtomicLong mono) {
        TvSyncClock clock = new TvSyncClock(mono::get);
        clock.onConfirmedSessionLifecycle("conn-A", "tv-A", 3L, 10L);
        return clock;
    }

    @Test
    void unboundAndStaleContextPacketsAreIgnoredWithoutResettingState() {
        AtomicLong mono = new AtomicLong(10_000L);
        TvSyncClock clock = new TvSyncClock(mono::get);
        TvStateAnchorFrame a = anchor("conn-A", "tv-A", 3L, 1L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT, clock.evaluate(a, 5_000L).mode());
        assertFalse(clock.isBound());

        clock = boundClock(mono);
        // old connection / old tv / old subscription / old timeline: all ignored, clock stays bound to A
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(anchor("conn-B", "tv-A", 3L, 1L, 10L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(anchor("conn-A", "tv-B", 3L, 1L, 10L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(anchor("conn-A", "tv-A", 2L, 1L, 10L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 5_000L, 10_000L), 5_000L).mode());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(anchor("conn-A", "tv-A", 3L, 99L, 9L, 0L,
                        TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 10_000L), 0L).mode());
        assertTrue(clock.isBound());
        assertEquals("conn-A", clock.activeConnectionId());
        assertEquals("tv-A", clock.activeTvId());
        assertFalse(clock.hasAppliedInitialSnapshot());

        // the current context packet still works afterwards
        TvSyncClock.Result ok = clock.evaluate(a, 5_000L);
        assertEquals(TvSyncClock.Mode.HOLD, ok.mode());
        assertTrue(clock.hasAppliedInitialSnapshot());
    }

    @Test
    void confirmedLifecycleRebindWaitsForInitialSnapshot() {
        AtomicLong mono = new AtomicLong(20_000L);
        TvSyncClock clock = boundClock(mono);
        clock.evaluate(anchor("conn-A", "tv-A", 3L, 5L, 10L, 1L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 20_000L), 1_000L);
        assertTrue(clock.hasAppliedInitialSnapshot());

        clock.onConfirmedSessionLifecycle("conn-B", "tv-B", 1L, 0L);
        assertFalse(clock.hasAppliedInitialSnapshot());
        assertEquals(-1L, clock.lastAppliedStateRevision());
        // old context now ignored, new context accepted as a fresh initial snapshot
        // (even with a lower revision number than the previous binding had reached)
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(anchor("conn-A", "tv-A", 3L, 6L, 10L, 1L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 20_000L), 1_000L).mode());
        TvSyncClock.Result result = clock.evaluate(anchor("conn-B", "tv-B", 1L, 1L, 0L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 2_000L, 20_000L), 2_000L);
        assertEquals(TvSyncClock.Mode.HOLD, result.mode());

        clock.onConfirmedDisconnect();
        assertFalse(clock.isBound());
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_CONTEXT,
                clock.evaluate(anchor("conn-B", "tv-B", 1L, 2L, 0L, 0L,
                        TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 2_000L, 20_000L), 2_000L).mode());
    }

    @Test
    void staleRevisionIdempotentResendAndSameRevisionConflict() {
        AtomicLong mono = new AtomicLong(30_000L);
        TvSyncClock clock = boundClock(mono);
        TvStateAnchorFrame rev5 = anchor("conn-A", "tv-A", 3L, 5L, 10L, 7L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 30_000L);
        clock.evaluate(rev5, 10_000L);

        // late older pause/seek packet is discarded, not applied
        TvSyncClock.Result stale = clock.evaluate(anchor("conn-A", "tv-A", 3L, 4L, 10L, 9L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 0L, 30_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.IGNORE_STALE_REVISION, stale.mode());
        assertEquals(5L, clock.lastAppliedStateRevision());
        assertEquals(7L, clock.lastExplicitSeekSeq());

        // identical resend is a no-op
        assertEquals(TvSyncClock.Mode.IDEMPOTENT_NOOP, clock.evaluate(rev5, 10_000L).mode());

        // same revision, contradictory content: not applied
        TvSyncClock.Result conflict = clock.evaluate(anchor("conn-A", "tv-A", 3L, 5L, 10L, 7L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 10_000L, 30_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.CONFLICT_RESYNC_REQUIRED, conflict.mode());
        assertEquals(5L, clock.lastAppliedStateRevision());

        // next revision applies normally
        TvSyncClock.Result next = clock.evaluate(anchor("conn-A", "tv-A", 3L, 6L, 10L, 7L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 11_000L, 30_010L), 11_010L);
        assertEquals(TvSyncClock.Mode.HOLD, next.mode());
    }

    @Test
    void timelineProgressionAcceptedWhenRevisionAdvances() {
        AtomicLong mono = new AtomicLong(40_000L);
        TvSyncClock clock = boundClock(mono);
        clock.evaluate(anchor("conn-A", "tv-A", 3L, 5L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 1_000L, 40_000L), 1_000L);
        TvSyncClock.Result progressed = clock.evaluate(anchor("conn-A", "tv-A", 3L, 6L, 11L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 0L, 40_000L), 0L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, progressed.mode());
        assertEquals(11L, clock.activeTimelineGeneration());
    }

    @Test
    void stoppedStatesTakePriorityOverSeekability() {
        AtomicLong mono = new AtomicLong(50_000L);
        TvSyncClock clock = boundClock(mono);
        long rev = 1L;
        for (TvStateAnchorFrame.PlayState state : new TvStateAnchorFrame.PlayState[] {
                TvStateAnchorFrame.PlayState.IDLE, TvStateAnchorFrame.PlayState.ERROR,
                TvStateAnchorFrame.PlayState.BUFFERING}) {
            TvSyncClock.Result r = clock.evaluate(anchor("conn-A", "tv-A", 3L, rev++, 10L, 0L, state,
                    seekableMedia(), 5_000L, 50_000L), 60_000L);
            assertEquals(TvSyncClock.Mode.STOPPED_OR_HOLD, r.mode(), state.name());
            assertEquals(0.0d, r.playbackRate(), 0.0d);
        }
        // PAUSED with small drift: hold at rate 0, no rate correction
        TvSyncClock.Result paused = clock.evaluate(anchor("conn-A", "tv-A", 3L, rev++, 10L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 50_000L), 5_100L);
        assertEquals(TvSyncClock.Mode.HOLD, paused.mode());
        assertEquals(0.0d, paused.playbackRate(), 0.0d);
        // PAUSED seekable with large drift: still-position hard seek at rate 0
        TvSyncClock.Result pausedSeek = clock.evaluate(anchor("conn-A", "tv-A", 3L, rev++, 10L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 5_000L, 50_000L), 0L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, pausedSeek.mode());
        assertEquals(0.0d, pausedSeek.playbackRate(), 0.0d);
        assertEquals(5_000L, pausedSeek.targetPositionMs());
        // PAUSED non-seekable never seeks even with large drift
        TvSyncClock.Result pausedLive = clock.evaluate(anchor("conn-A", "tv-A", 3L, rev, 10L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, liveMedia(), 5_000L, 50_000L), 0L);
        assertEquals(TvSyncClock.Mode.HOLD, pausedLive.mode());
    }

    @Test
    void playingDriftBandsAndHardSeekCooldown() {
        AtomicLong mono = new AtomicLong(100_000L);
        TvSyncClock clock = boundClock(mono);
        // anchor pos 10_000 at mono 100_000 (no offset estimate: anchor epoch compared to mono)
        TvSyncClock.Result initial = clock.evaluate(anchor("conn-A", "tv-A", 3L, 1L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.HOLD, initial.mode());

        // drift 250 -> HOLD; 251..1200 -> SOFT; >1200 -> HARD (first time)
        assertEquals(TvSyncClock.Mode.HOLD, clock.evaluate(anchor("conn-A", "tv-A", 3L, 2L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 9_750L).mode());
        TvSyncClock.Result soft = clock.evaluate(anchor("conn-A", "tv-A", 3L, 3L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 9_400L);
        assertEquals(TvSyncClock.Mode.SOFT_ADJUST, soft.mode());
        assertEquals(1.05d, soft.playbackRate(), 0.0d);
        TvSyncClock.Result softDown = clock.evaluate(anchor("conn-A", "tv-A", 3L, 4L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 10_600L);
        assertEquals(TvSyncClock.Mode.SOFT_ADJUST, softDown.mode());
        assertEquals(0.95d, softDown.playbackRate(), 0.0d);

        TvSyncClock.Result hard = clock.evaluate(anchor("conn-A", "tv-A", 3L, 5L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_000L, 100_000L), 8_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, hard.mode());
        assertEquals(10_000L, hard.targetPositionMs());

        // within 1500ms cooldown a second large drift only soft-adjusts
        mono.set(100_500L);
        TvSyncClock.Result cooled = clock.evaluate(anchor("conn-A", "tv-A", 3L, 6L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 10_500L, 100_500L), 8_000L);
        assertEquals(TvSyncClock.Mode.SOFT_ADJUST, cooled.mode());

        // after cooldown it hard-seeks again
        mono.set(102_000L);
        TvSyncClock.Result hardAgain = clock.evaluate(anchor("conn-A", "tv-A", 3L, 7L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 12_000L, 102_000L), 8_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, hardAgain.mode());

        // explicit seek sequence advance ignores the cooldown
        mono.set(102_100L);
        TvSyncClock.Result explicit = clock.evaluate(anchor("conn-A", "tv-A", 3L, 8L, 10L, 1L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 12_100L, 102_100L), 8_000L);
        assertEquals(TvSyncClock.Mode.HARD_SEEK, explicit.mode());
    }

    @Test
    void liveAndUnknownSeekabilityPassThroughWithoutCorrection() {
        AtomicLong mono = new AtomicLong(200_000L);
        TvSyncClock clock = boundClock(mono);
        TvSyncClock.Result live = clock.evaluate(anchor("conn-A", "tv-A", 3L, 1L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, liveMedia(), 10_000L, 200_000L), 0L);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, live.mode());
        assertEquals(1.0d, live.playbackRate(), 0.0d);

        TvSharedMediaView unknown = new TvSharedMediaView("v", TvMediaReference.ServiceCandidate.YOUTUBE, "t",
                1L, "", TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        TvSyncClock.Result unk = clock.evaluate(anchor("conn-A", "tv-A", 3L, 2L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, unknown, 10_000L, 200_000L), 0L);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, unk.mode());

        TvSyncClock.Result noMedia = clock.evaluate(anchor("conn-A", "tv-A", 3L, 3L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, null, 10_000L, 200_000L), 0L);
        assertEquals(TvSyncClock.Mode.LIVE_PASSTHROUGH, noMedia.mode());
    }

    @Test
    void pingPongValidationEstimateAndRejections() {
        AtomicLong mono = new AtomicLong(EPOCH - 5_000L);
        TvSyncClock clock = new TvSyncClock(mono::get);
        clock.onConfirmedSessionLifecycle("conn-A", "tv-A", 3L, 10L);

        long sendMono = mono.get();
        clock.registerPing("ping-1", 10_000L);
        assertEquals(1, clock.pendingPingCount());
        mono.set(sendMono + 200L);
        boolean accepted = clock.observePong(new TvClockPongFrame("ping-1", 3L, sendMono, EPOCH - 4_900L, 0L));
        assertTrue(accepted);
        assertTrue(clock.hasOffsetEstimate());
        assertEquals(0, clock.pendingPingCount());
        // offset ~ serverEpoch - midpoint(send, send+200) = (EPOCH-4900) - (EPOCH-4900) = ~0 within EMA first sample
        assertEquals(0.0d, clock.estimatedServerMinusMonoMs(), 1.0d);

        // unknown ping id rejected
        assertFalse(clock.observePong(new TvClockPongFrame("nope", 3L, sendMono, EPOCH, 0L)));
        // wrong subscription generation rejected
        clock.registerPing("ping-2", 10_000L);
        long send2 = mono.get();
        mono.set(send2 + 100L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-2", 99L, send2, EPOCH, 0L)));
        // wrong client send time rejected
        clock.registerPing("ping-3", 10_000L);
        long send3 = mono.get();
        mono.set(send3 + 100L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-3", 3L, send3 - 100L, EPOCH, 0L)));
        // expired local deadline rejected
        clock.registerPing("ping-4", 1_000L);
        long send4 = mono.get();
        mono.set(send4 + 1_001L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-4", 3L, send4, EPOCH, 0L)));
        // RTT > 5000 rejected even inside a longer TTL
        clock.registerPing("ping-5", 60_000L);
        long send5 = mono.get();
        mono.set(send5 + 5_001L);
        assertFalse(clock.observePong(new TvClockPongFrame("ping-5", 3L, send5, EPOCH, 0L)));
        // RTT exactly 5000 accepted
        clock.registerPing("ping-6", 60_000L);
        long send6 = mono.get();
        mono.set(send6 + 5_000L);
        assertTrue(clock.observePong(new TvClockPongFrame("ping-6", 3L, send6, EPOCH, 0L)));
    }

    @Test
    void monoClockRetreatAndJumpResetEstimate() {
        AtomicLong mono = new AtomicLong(300_000L);
        TvSyncClock clock = boundClock(mono);
        clock.registerPing("p1", 10_000L);
        long send = mono.get();
        mono.set(send + 100L);
        assertTrue(clock.observePong(new TvClockPongFrame("p1", 3L, send, EPOCH, 0L)));
        assertTrue(clock.hasOffsetEstimate());

        // jump forward >30s between observations: sample discarded, estimate reset
        clock.registerPing("p2", 120_000L);
        long send2 = mono.get();
        mono.set(send2 + 40_000L);
        assertFalse(clock.observePong(new TvClockPongFrame("p2", 3L, send2, EPOCH, 0L)));
        assertFalse(clock.hasOffsetEstimate());
    }

    /** Establishes an offset estimate of exactly 0 at the current mono value. */
    private static void establishZeroOffset(TvSyncClock clock, AtomicLong mono, String pingId) {
        long send = mono.get();
        clock.registerPing(pingId, 60_000L);
        mono.set(send + 200L);
        long serverEpochAtMidpoint = send + 100L;
        assertTrue(clock.observePong(new TvClockPongFrame(pingId, 3L, send, serverEpochAtMidpoint, 0L)));
        assertTrue(clock.hasOffsetEstimate());
    }

    @Test
    void longPlaybackGapDoesNotResetEstimate() {
        AtomicLong mono = new AtomicLong(EPOCH - 10_000L);
        TvSyncClock clock = boundClock(mono);
        establishZeroOffset(clock, mono, "gap-ping");
        // 35 seconds pass during ordinary playback, then an anchor arrives.
        mono.addAndGet(35_000L);
        long serverNow = mono.get(); // offset estimate is 0
        TvSyncClock.Result result = clock.evaluate(anchor("conn-A", "tv-A", 3L, 1L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 60_000L, serverNow), 60_000L);
        assertEquals(TvSyncClock.Mode.HOLD, result.mode());
        assertTrue(clock.hasOffsetEstimate());
    }

    @Test
    void withoutEstimateEpochAndMonoAxesAreNeverMixed() {
        AtomicLong mono = new AtomicLong(1_000L);
        TvSyncClock clock = boundClock(mono);
        assertFalse(clock.hasOffsetEstimate());
        // Server epoch far in the mono future: elapsed must be treated as 0, no hard seek.
        TvSyncClock.Result farFuture = clock.evaluate(anchor("conn-A", "tv-A", 3L, 1L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 50_000L, EPOCH), 50_000L);
        assertEquals(TvSyncClock.Mode.HOLD, farFuture.mode());
        // Server epoch far in the mono past: likewise a still anchor position.
        TvSyncClock.Result farPast = clock.evaluate(anchor("conn-A", "tv-A", 3L, 2L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 50_000L, 1_000L), 50_000L);
        assertEquals(TvSyncClock.Mode.HOLD, farPast.mode());
    }

    @Test
    void pausedPositionStaysStillAsTimePasses() {
        AtomicLong mono = new AtomicLong(EPOCH - 10_000L);
        TvSyncClock clock = boundClock(mono);
        establishZeroOffset(clock, mono, "paused-ping");
        mono.addAndGet(5_000L);
        long serverNow = mono.get();
        // Anchor says paused at 10,000 five seconds ago; still position must be 10,000.
        TvSyncClock.Result result = clock.evaluate(anchor("conn-A", "tv-A", 3L, 1L, 10L, 0L,
                TvStateAnchorFrame.PlayState.PAUSED, seekableMedia(), 10_000L, serverNow - 5_000L), 10_000L);
        assertEquals(TvSyncClock.Mode.HOLD, result.mode());
        assertEquals(0.0d, result.playbackRate(), 0.0d);
    }

    @Test
    void tamperedPongDoesNotDestroyLegitimatePendingPing() {
        AtomicLong mono = new AtomicLong(500_000L);
        TvSyncClock clock = boundClock(mono);
        clock.registerPing("real", 60_000L);
        long send = mono.get();
        mono.set(send + 100L);
        // wrong generation, then wrong client send time: both rejected, ping survives
        assertFalse(clock.observePong(new TvClockPongFrame("real", 99L, send, EPOCH, 0L)));
        assertEquals(1, clock.pendingPingCount());
        assertFalse(clock.observePong(new TvClockPongFrame("real", 3L, send - 1L, EPOCH, 0L)));
        assertEquals(1, clock.pendingPingCount());
        // the legitimate pong still succeeds afterwards
        assertTrue(clock.observePong(new TvClockPongFrame("real", 3L, send, send + 50L, 0L)));
        assertEquals(0, clock.pendingPingCount());
        assertTrue(clock.hasOffsetEstimate());
    }

    @Test
    void monoRetreatResetsEstimateAndClearsPending() {
        AtomicLong mono = new AtomicLong(600_000L);
        TvSyncClock clock = boundClock(mono);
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
        TvSyncClock clock = boundClock(mono);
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
        TvSyncClock clock = boundClock(mono);
        establishZeroOffset(clock, mono, "offset-p1");
        clock.registerPing("offset-p2", 60_000L);
        long send2 = mono.get();
        mono.set(send2 + 100L);
        // pong claims a server time 60 seconds away from the established offset
        long midpoint = send2 + 50L;
        assertFalse(clock.observePong(new TvClockPongFrame("offset-p2", 3L, send2, midpoint + 60_000L, 0L)));
        assertFalse(clock.hasOffsetEstimate());
        assertEquals(0, clock.pendingPingCount());
    }

    @Test
    void queueRevisionTrackedIndependentlyOfStateRevision() {
        AtomicLong mono = new AtomicLong(400_000L);
        TvSyncClock clock = boundClock(mono);
        TvStateAnchorFrame a = new TvStateAnchorFrame("conn-A", "tv-A", 3L, 1L, 10L, 42L, 0L, "world",
                0, 64, 0, TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "o", TvStateAnchorFrame.PermissionMode.PUBLIC,
                TvStateAnchorFrame.PlayState.PLAYING, seekableMedia(), 0L, 400_000L, 1.0d, 3, 1);
        clock.evaluate(a, 0L);
        assertEquals(42L, clock.lastQueueRevision());
        // same state revision resend does not disturb queue tracking
        clock.evaluate(a, 0L);
        assertEquals(42L, clock.lastQueueRevision());
    }
}
