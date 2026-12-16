package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeHudSyncStateTest {
    private static final UUID WORLD_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID WORLD_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private static LifeHudSyncState syncedHud() {
        LifeHudSyncState hud = new LifeHudSyncState();
        hud.onWorldChanged(1L, WORLD_A, 1L);
        assertTrue(hud.onHudSnapshot(LifeWireCodecTest.goldenHudSnapshot()));
        return hud;
    }

    private static LifeWireCodec.HudSnapshot snapshot(long session, long worldGen, long seq) {
        LifeWireCodec.HudSnapshot golden = LifeWireCodecTest.goldenHudSnapshot();
        return new LifeWireCodec.HudSnapshot(session, worldGen, seq, golden.mains(), golden.cooldowns(),
                golden.hasPinnedQuest(), golden.pinnedQuest(), golden.floats());
    }

    @Test
    void initialStateClosed() {
        LifeHudSyncState hud = new LifeHudSyncState();
        assertEquals(0L, hud.currentSessionGen());
        assertEquals(0L, hud.watermarkSeq());
        assertEquals(0L, hud.requiredSnapshotMinSeq());
        assertEquals(LifeHudSyncState.HudSyncState.AWAITING_SNAPSHOT, hud.syncState());
        assertFalse(hud.isHudOpen());
    }

    @Test
    void snapshotOpensAndGoldenDeltasApply() {
        LifeHudSyncState hud = syncedHud();
        assertTrue(hud.isHudOpen());
        assertEquals(1L, hud.watermarkSeq());
        assertEquals(1, hud.mains().size());
        assertEquals(1, hud.cooldowns().size());

        // 3b: cooldown delete (0,0) removes the MINER slot1 cooldown.
        assertTrue(hud.onHudDelta(LifeWireCodecTest.goldenHudDeltaDelete()));
        assertEquals(2L, hud.watermarkSeq());
        assertTrue(hud.cooldowns().isEmpty());
        assertTrue(hud.isHudOpen());

        // 3c: pinned quest delta in snapshot-identical shape.
        assertTrue(hud.onHudDelta(LifeWireCodecTest.goldenHudDeltaPinned()));
        assertEquals(3L, hud.watermarkSeq());
        assertEquals(new LifeWireCodec.PinnedQuest(0, 3, 10, 0), hud.pinnedQuest());
        assertTrue(hud.isHudOpen());
    }

    @Test
    void deltaAppliesMainsFloatsAndFifoTrim() {
        LifeHudSyncState hud = syncedHud();
        var manyFloats = new java.util.ArrayList<LifeWireCodec.FloatEntry>();
        for (int i = 0; i < 8; i++) {
            manyFloats.add(new LifeWireCodec.FloatEntry(1, 0, i));
        }
        LifeWireCodec.HudDelta append = new LifeWireCodec.HudDelta(1L, 1L, 1L, 2L, 0x09,
                java.util.List.of(), null, null, null, manyFloats);
        assertTrue(hud.onHudDelta(append));
        assertTrue(hud.mains().isEmpty());
        assertEquals(8, hud.floats().size());

        LifeWireCodec.HudDelta more = new LifeWireCodec.HudDelta(1L, 1L, 2L, 3L, 0x08, null, null, null, null,
                java.util.List.of(new LifeWireCodec.FloatEntry(1, 0, 99L)));
        assertTrue(hud.onHudDelta(more));
        assertEquals(8, hud.floats().size());
        assertEquals(99L, hud.floats().get(7).amountMinorOrXp());
        assertEquals(1L, hud.floats().get(0).amountMinorOrXp()); // oldest (0) trimmed FIFO
    }

    @Test
    void gapDeltaRaisesRequiredSnapshotMinAndRejectsOldSnapshot() {
        LifeHudSyncState hud = syncedHud();
        assertTrue(hud.onHudDelta(LifeWireCodecTest.goldenHudDeltaDelete())); // watermark 2
        LifeWireCodec.HudDelta gap = new LifeWireCodec.HudDelta(1L, 1L, 5L, 6L, 0x02, null,
                java.util.List.of(new LifeWireCodec.CooldownEntry(0, 1, 0, 0)), null, null, null);
        assertFalse(hud.onHudDelta(gap));
        assertEquals(2L, hud.watermarkSeq()); // not advanced
        assertEquals(6L, hud.requiredSnapshotMinSeq());
        assertFalse(hud.activeSnapshotPresent());
        assertFalse(hud.isHudOpen());
        assertEquals(LifeHudSyncState.HudSyncState.RESYNC_REQUIRED, hud.syncState());

        assertFalse(hud.onHudSnapshot(snapshot(1L, 1L, 3L))); // seq 3 < required 6
        assertFalse(hud.isHudOpen());
        assertTrue(hud.onHudSnapshot(snapshot(1L, 1L, 6L)));
        assertTrue(hud.isHudOpen());
        assertEquals(6L, hud.watermarkSeq());
        assertEquals(6L, hud.requiredSnapshotMinSeq());
    }

    @Test
    void staleSnapshotAndDeltaAreIgnoredWhileSynced() {
        LifeHudSyncState hud = syncedHud();
        assertTrue(hud.onHudDelta(LifeWireCodecTest.goldenHudDeltaDelete())); // seq2, cooldown gone
        assertFalse(hud.onHudSnapshot(snapshot(1L, 1L, 1L))); // old snapshot
        assertTrue(hud.isHudOpen());
        assertTrue(hud.cooldowns().isEmpty());
        assertFalse(hud.onHudDelta(LifeWireCodecTest.goldenHudDeltaDelete())); // seq2 duplicate
        assertTrue(hud.isHudOpen());
        assertEquals(2L, hud.watermarkSeq());
    }

    @Test
    void clearAdoptsAndBlocksFollowingDelta() {
        LifeHudSyncState hud = syncedHud();
        assertTrue(hud.onHudClear(new LifeWireCodec.HudClear(1L, 1L, 2L, 1)));
        assertEquals(2L, hud.watermarkSeq());
        assertFalse(hud.activeSnapshotPresent());
        assertEquals(LifeHudSyncState.HudSyncState.AWAITING_SNAPSHOT, hud.syncState());
        assertFalse(hud.isHudOpen());
        // A delta after CLEAR has no snapshot base and raises the required bound.
        assertFalse(hud.onHudDelta(LifeWireCodecTest.goldenHudDeltaPinned())); // seq3 base2, no snapshot
        assertEquals(3L, hud.requiredSnapshotMinSeq());
        assertEquals(LifeHudSyncState.HudSyncState.RESYNC_REQUIRED, hud.syncState());
        assertTrue(hud.onHudSnapshot(snapshot(1L, 1L, 3L)));
        assertTrue(hud.isHudOpen());
    }

    @Test
    void staleClearDoesNotBreakActiveHud() {
        LifeHudSyncState hud = syncedHud();
        assertFalse(hud.onHudClear(new LifeWireCodec.HudClear(1L, 1L, 1L, 1))); // seq == watermark
        assertTrue(hud.isHudOpen());
        assertEquals(1L, hud.requiredSnapshotMinSeq());
    }

    @Test
    void unknownWorldSnapshotOnlyRaisesBound() {
        LifeHudSyncState hud = new LifeHudSyncState();
        // First frame of session 1: world forced unknown, bound recorded, display closed.
        assertFalse(hud.onHudSnapshot(snapshot(1L, 1L, 5L)));
        assertEquals(1L, hud.currentSessionGen());
        assertEquals(1L, hud.currentWorldTransitionGen());
        assertNull(hud.activeWorldId());
        assertEquals(0L, hud.watermarkSeq());
        assertEquals(5L, hud.requiredSnapshotMinSeq());
        assertFalse(hud.isHudOpen());
        hud.onWorldChanged(1L, WORLD_A, 1L);
        assertEquals(WORLD_A, hud.activeWorldId());
        assertFalse(hud.isHudOpen());
        assertFalse(hud.onHudSnapshot(snapshot(1L, 1L, 4L))); // below bound
        assertTrue(hud.onHudSnapshot(snapshot(1L, 1L, 5L)));
        assertTrue(hud.isHudOpen());
    }

    @Test
    void newSessionDeltaIsNeverApplied() {
        LifeHudSyncState hud = syncedHud();
        LifeWireCodec.HudDelta delta = new LifeWireCodec.HudDelta(2L, 1L, 1L, 2L, 0x02, null,
                java.util.List.of(new LifeWireCodec.CooldownEntry(0, 1, 0, 0)), null, null, null);
        assertFalse(hud.onHudDelta(delta));
        assertNull(hud.activeWorldId());
        assertEquals(0L, hud.watermarkSeq());
        assertEquals(2L, hud.requiredSnapshotMinSeq());
        assertFalse(hud.isHudOpen());
        assertTrue(hud.mains().isEmpty());
    }

    @Test
    void newSessionClearSetsWatermarkWithoutOpening() {
        LifeHudSyncState hud = syncedHud();
        assertFalse(hud.onHudClear(new LifeWireCodec.HudClear(2L, 1L, 7L, 1)));
        assertEquals(7L, hud.watermarkSeq());
        assertEquals(7L, hud.requiredSnapshotMinSeq());
        assertEquals(LifeHudSyncState.HudSyncState.AWAITING_SNAPSHOT, hud.syncState());
        assertNull(hud.activeWorldId());
        hud.onWorldChanged(2L, WORLD_B, 1L);
        assertFalse(hud.isHudOpen());
        assertFalse(hud.onHudSnapshot(snapshot(2L, 1L, 7L))); // seq == watermark: stale
        assertTrue(hud.onHudSnapshot(snapshot(2L, 1L, 8L)));
        assertTrue(hud.isHudOpen());
    }

    @Test
    void worldChangeAtoBtoAStaleFramesDropped() {
        LifeHudSyncState hud = syncedHud();
        // Leading new-world frame before its notification: bound only, display closed.
        assertFalse(hud.onHudSnapshot(snapshot(1L, 2L, 60L)));
        assertNull(hud.activeWorldId());
        assertEquals(60L, hud.requiredSnapshotMinSeq());
        assertEquals(1L, hud.watermarkSeq());
        assertFalse(hud.isHudOpen());
        // Stale notification must not reopen (R4).
        hud.onWorldChanged(1L, WORLD_A, 1L);
        assertNull(hud.activeWorldId());
        // Confirming the new world still leaves the HUD closed until adoption.
        hud.onWorldChanged(1L, WORLD_B, 2L);
        assertEquals(WORLD_B, hud.activeWorldId());
        assertFalse(hud.isHudOpen());
        assertEquals(1L, hud.watermarkSeq()); // kept in same session
        // Old-world frame (gen 1) with a high seq must not revive the HUD.
        assertFalse(hud.onHudSnapshot(snapshot(1L, 1L, 50L)));
        assertFalse(hud.isHudOpen());
        assertEquals(1L, hud.watermarkSeq());
        assertEquals(WORLD_B, hud.activeWorldId());
        // After onWorldChanged(WORLD_B, 2) confirmation, seq 60 is adopted:
        // activeWorldId != null and seq > watermark && seq >= required (spec 3.6.3).
        assertFalse(hud.onHudSnapshot(snapshot(1L, 2L, 59L)));
        assertTrue(hud.onHudSnapshot(snapshot(1L, 2L, 60L)));
        assertEquals(WORLD_B, hud.activeWorldId());
        assertEquals(60L, hud.watermarkSeq());
        assertTrue(hud.isHudOpen());
    }

    @Test
    void oldSessionNotificationAfterSessionSwitchIgnored() {
        LifeHudSyncState hud = syncedHud();
        assertFalse(hud.onHudSnapshot(snapshot(2L, 1L, 1L))); // session switch, world unknown
        assertEquals(2L, hud.currentSessionGen());
        assertNull(hud.activeWorldId());
        hud.onWorldChanged(1L, WORLD_A, 5L); // old session notification
        assertNull(hud.activeWorldId());
        assertEquals(1L, hud.currentWorldTransitionGen());
        hud.onWorldChanged(2L, WORLD_B, 1L);
        assertEquals(WORLD_B, hud.activeWorldId());
        assertFalse(hud.isHudOpen()); // bound (seq>=1) still requires a fresh snapshot adoption path
        assertTrue(hud.onHudSnapshot(snapshot(2L, 1L, 2L)));
        assertTrue(hud.isHudOpen());
    }
}
