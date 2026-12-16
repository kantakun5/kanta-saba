package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeVfxSyncStateTest {
    private static final UUID WORLD_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID WORLD_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID GOLDEN_WORLD = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static LifeWireCodec.WandGhost wand(long session, long worldGen, long seq, UUID world, int ttl) {
        return new LifeWireCodec.WandGhost(session, worldGen, seq, world, ttl, 0,
                List.of(new LifeWireCodec.WandCell(10, 64, -5, 0)));
    }

    private static LifeWireCodec.SonarPoints sonar(long session, long worldGen, long seq, UUID world, int ttl) {
        return new LifeWireCodec.SonarPoints(session, worldGen, seq, world, ttl,
                List.of(new LifeWireCodec.SonarPoint(1, 64, 2, 1)));
    }

    @Test
    void goldenWandGhostAdopts() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, GOLDEN_WORLD, 1L);
        assertTrue(vfx.onWandGhost(LifeWireCodecTest.goldenWandGhost(), 1_000L));
        assertEquals(1L, vfx.wandWatermarkSeq());
        assertEquals(2, vfx.wandCells().size());
        assertTrue(vfx.isWandVisible(1_500L));
        assertFalse(vfx.isSonarVisible(1_500L));
    }

    @Test
    void ttlExpiryClearsDataButKeepsWatermark() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, GOLDEN_WORLD, 1L);
        assertTrue(vfx.onWandGhost(LifeWireCodecTest.goldenWandGhost(), 1_000L)); // ttl 2000
        assertTrue(vfx.isWandVisible(2_999L));
        assertFalse(vfx.isWandVisible(3_000L)); // now >= received + ttl
        assertEquals(1L, vfx.wandWatermarkSeq()); // never reset
        assertTrue(vfx.wandCells().isEmpty());
        // A late resend of the same seq cannot revive it.
        assertFalse(vfx.onWandGhost(LifeWireCodecTest.goldenWandGhost(), 3_100L));
        assertFalse(vfx.isWandVisible(3_100L));
    }

    @Test
    void sonarAndWandShareSeqSpaceButTrackPerKind() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onSonarPoints(sonar(1L, 1L, 1L, WORLD_A, 5_000), 100L));
        assertTrue(vfx.onWandGhost(wand(1L, 1L, 1L, WORLD_A, 5_000), 100L)); // same seq number, other kind
        assertTrue(vfx.isSonarVisible(200L));
        assertTrue(vfx.isWandVisible(200L));
        assertEquals(1L, vfx.sonarWatermarkSeq());
        assertEquals(1L, vfx.wandWatermarkSeq());
    }

    @Test
    void vfxClearAllEvaluatesKindsIndependently() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onSonarPoints(sonar(1L, 1L, 10L, WORLD_A, 5_000), 100L));
        assertTrue(vfx.onWandGhost(wand(1L, 1L, 3L, WORLD_A, 5_000), 100L));
        // CLEAR(ALL, 5): sonar watermark 10 stays, wand watermark 3 -> 5 and wand clears.
        assertTrue(vfx.onVfxClear(new LifeWireCodec.VfxClear(1L, 1L, 5L, 0), 200L));
        assertEquals(10L, vfx.sonarWatermarkSeq());
        assertEquals(5L, vfx.wandWatermarkSeq());
        assertTrue(vfx.isSonarVisible(200L));
        assertFalse(vfx.isWandVisible(200L));
        // Stale clear does nothing.
        assertFalse(vfx.onVfxClear(new LifeWireCodec.VfxClear(1L, 1L, 5L, 0), 300L));
        assertTrue(vfx.isSonarVisible(300L));
    }

    @Test
    void vfxClearKindsSelective() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onSonarPoints(sonar(1L, 1L, 1L, WORLD_A, 5_000), 100L));
        assertTrue(vfx.onWandGhost(wand(1L, 1L, 2L, WORLD_A, 5_000), 100L));
        assertTrue(vfx.onVfxClear(new LifeWireCodec.VfxClear(1L, 1L, 3L, 1), 200L)); // SONAR only
        assertFalse(vfx.isSonarVisible(200L));
        assertTrue(vfx.isWandVisible(200L));
        assertEquals(2L, vfx.wandWatermarkSeq());
        assertTrue(vfx.onVfxClear(new LifeWireCodec.VfxClear(1L, 1L, 4L, 2), 300L)); // WAND only
        assertFalse(vfx.isWandVisible(300L));
    }

    @Test
    void unknownWorldAndWorldMismatchNeverDraw() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        // New session frame first: world forced unknown, watermark only.
        assertFalse(vfx.onWandGhost(wand(1L, 1L, 1L, WORLD_A, 5_000), 100L));
        assertEquals(1L, vfx.wandWatermarkSeq());
        assertNull(vfx.activeWorldId());
        assertFalse(vfx.isWandVisible(200L));
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        // Same seq now is stale for this kind.
        assertFalse(vfx.onWandGhost(wand(1L, 1L, 1L, WORLD_A, 5_000), 300L));
        assertTrue(vfx.onWandGhost(wand(1L, 1L, 2L, WORLD_A, 5_000), 300L));
        assertTrue(vfx.isWandVisible(400L));
        // Mismatched worldId closes drawing (watermark still advances).
        assertFalse(vfx.onWandGhost(wand(1L, 1L, 3L, WORLD_B, 5_000), 500L));
        assertEquals(3L, vfx.wandWatermarkSeq());
        assertFalse(vfx.isWandVisible(500L));
        assertTrue(vfx.wandCells().isEmpty());
    }

    @Test
    void zeroCountPacketIsExplicitClear() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onSonarPoints(sonar(1L, 1L, 1L, WORLD_A, 5_000), 100L));
        LifeWireCodec.SonarPoints empty = new LifeWireCodec.SonarPoints(1L, 1L, 2L, WORLD_A, 1_000, List.of());
        assertTrue(vfx.onSonarPoints(empty, 200L));
        assertEquals(2L, vfx.sonarWatermarkSeq());
        assertTrue(vfx.sonarPoints().isEmpty());
        assertFalse(vfx.isSonarVisible(200L));
    }

    @Test
    void worldChangeClearsKeepsSameSessionWatermarksAndBlocksABA() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onWandGhost(wand(1L, 1L, 7L, WORLD_A, 5_000), 100L));
        vfx.onWorldChanged(1L, WORLD_B, 2L);
        assertFalse(vfx.isWandVisible(200L)); // closed immediately
        assertEquals(7L, vfx.wandWatermarkSeq()); // kept within the session
        // Old A frame (gen 1, higher seq) dropped.
        assertFalse(vfx.onWandGhost(wand(1L, 1L, 99L, WORLD_A, 5_000), 300L));
        assertEquals(7L, vfx.wandWatermarkSeq());
        // New B frame with seq <= kept watermark cannot draw either.
        assertFalse(vfx.onWandGhost(wand(1L, 2L, 7L, WORLD_B, 5_000), 400L));
        assertTrue(vfx.onWandGhost(wand(1L, 2L, 8L, WORLD_B, 5_000), 400L));
        assertTrue(vfx.isWandVisible(500L));
    }

    @Test
    void leadingNewWorldFrameAndStaleNotification() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onSonarPoints(sonar(1L, 1L, 1L, WORLD_A, 5_000), 100L));
        // Leading gen-2 frame before the local notification.
        assertFalse(vfx.onSonarPoints(sonar(1L, 2L, 2L, WORLD_B, 5_000), 200L));
        assertEquals(2L, vfx.currentWorldTransitionGen());
        assertNull(vfx.activeWorldId());
        assertEquals(2L, vfx.sonarWatermarkSeq());
        assertFalse(vfx.isSonarVisible(200L));
        // Stale gen-1 notification must not reopen (R4).
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertNull(vfx.activeWorldId());
        vfx.onWorldChanged(1L, WORLD_B, 2L);
        assertEquals(WORLD_B, vfx.activeWorldId());
        assertFalse(vfx.isSonarVisible(300L)); // watermark-only frame never drew
        assertTrue(vfx.onSonarPoints(sonar(1L, 2L, 3L, WORLD_B, 5_000), 300L));
        assertTrue(vfx.isSonarVisible(400L));
    }

    @Test
    void sessionSwitchResetsBothWatermarksAndClearUpdates() {
        LifeVfxSyncState vfx = new LifeVfxSyncState();
        vfx.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(vfx.onSonarPoints(sonar(1L, 1L, 10L, WORLD_A, 5_000), 100L));
        assertTrue(vfx.onWandGhost(wand(1L, 1L, 11L, WORLD_A, 5_000), 100L));
        // New session VFX_CLEAR(ALL, 4): both watermarks reset then set to 4.
        assertFalse(vfx.onVfxClear(new LifeWireCodec.VfxClear(2L, 1L, 4L, 0), 200L));
        assertEquals(2L, vfx.currentSessionGen());
        assertEquals(1L, vfx.currentWorldTransitionGen());
        assertNull(vfx.activeWorldId());
        assertEquals(4L, vfx.sonarWatermarkSeq());
        assertEquals(4L, vfx.wandWatermarkSeq());
        assertFalse(vfx.isSonarVisible(200L));
        // Old session notification ignored.
        vfx.onWorldChanged(1L, WORLD_A, 9L);
        assertNull(vfx.activeWorldId());
        vfx.onWorldChanged(2L, WORLD_B, 1L);
        assertEquals(WORLD_B, vfx.activeWorldId());
        assertTrue(vfx.onSonarPoints(sonar(2L, 1L, 5L, WORLD_B, 5_000), 300L));
        assertTrue(vfx.isSonarVisible(400L));
    }
}
