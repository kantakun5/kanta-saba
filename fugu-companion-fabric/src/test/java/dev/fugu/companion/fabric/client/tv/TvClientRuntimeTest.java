package dev.fugu.companion.fabric.client.tv;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvSharedMediaView;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame.PermissionMode;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame.PlayState;
import org.junit.jupiter.api.Test;

/** Pure playback-position math of {@link TvClientRuntime} (B-280). */
class TvClientRuntimeTest {
    private static TvStateAnchorFrame frame(long durationSec, long anchorPosMs, long anchorEpochMs, double rate) {
        TvSharedMediaView media =
                new TvSharedMediaView(
                        "dQw4w9WgXcQ",
                        TvMediaReference.ServiceCandidate.YOUTUBE,
                        "title",
                        durationSec,
                        "",
                        TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                        TvMediaReference.Seekability.SEEKABLE,
                        false);
        return new TvStateAnchorFrame(
                "conn-1",
                "tv-1",
                1L,
                1L,
                1L,
                0L,
                0L,
                "world",
                60007.0,
                150.0,
                60010.0,
                TvFacing.SOUTH,
                TvSizeType.THEATER_4X3,
                TvMountType.WALL,
                "11111111-1111-1111-1111-111111111111",
                "owner",
                PermissionMode.EVERYONE,
                PlayState.PLAYING,
                media,
                anchorPosMs,
                anchorEpochMs,
                rate,
                0,
                0,
                "",
                0L);
    }

    @Test
    void advancesFromAnchorByElapsedTime() {
        // anchor at t=1000 with pos 5000; at t=3000 the position is 7000.
        assertEquals(7000L, TvClientRuntime.computeStartPositionMs(frame(100L, 5000L, 1000L, 1.0d), 3000L));
    }

    @Test
    void scalesElapsedTimeByPlaybackRate() {
        assertEquals(9000L, TvClientRuntime.computeStartPositionMs(frame(100L, 5000L, 1000L, 2.0d), 3000L));
    }

    @Test
    void clampsToDuration() {
        assertEquals(100_000L, TvClientRuntime.computeStartPositionMs(frame(100L, 5000L, 1000L, 1.0d), 999_999_999L));
    }

    @Test
    void unknownDurationOnlyClampsBelowAtZero() {
        assertEquals(0L, TvClientRuntime.computeStartPositionMs(frame(0L, 500L, 1000L, 1.0d), 0L));
        assertEquals(7000L, TvClientRuntime.computeStartPositionMs(frame(0L, 5000L, 1000L, 1.0d), 3000L));
    }

    @Test
    void zeroServerEpochKeepsAnchorPosition() {
        assertEquals(5000L, TvClientRuntime.computeStartPositionMs(frame(100L, 5000L, 0L, 1.0d), 999_999L));
    }
}
