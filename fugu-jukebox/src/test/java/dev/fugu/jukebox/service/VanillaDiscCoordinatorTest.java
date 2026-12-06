package dev.fugu.jukebox.service;

import dev.fugu.jukebox.service.VanillaDiscCoordinator.Action;
import dev.fugu.jukebox.service.VanillaDiscCoordinator.ActionType;
import dev.fugu.jukebox.service.VanillaDiscCoordinator.State;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VanillaDiscCoordinatorTest {
    @Test
    void standaloneVanillaDiscStaysIdleAndPassesThroughUnchanged() {
        VanillaDiscCoordinator coord = new VanillaDiscCoordinator();
        BlockKey key = new BlockKey(UUID.randomUUID(), 10, 64, 10);

        Action action = coord.onDiscInsert(
                key, "minecraft:music_disc.cat", "cat", 185_000L, 0L, false, 1000L
        );
        assertEquals(ActionType.VANILLA_PASSTHROUGH, action.type());
        assertTrue(coord.getState(key).isEmpty());
        assertEquals(ActionType.NO_OP, coord.onDiscEjectOrEnd(key, -1L).type());
    }

    @Test
    void interruptStacksCustomTrackIncrementsEpochAndRestoresOnEjectOrEnd() {
        VanillaDiscCoordinator coord = new VanillaDiscCoordinator();
        UUID world = UUID.randomUUID();
        BlockKey jb1 = new BlockKey(world, 10, 64, 10);
        BlockKey jb2 = new BlockKey(world, 12, 64, 10); // nearby second jukebox
        UUID inst1 = UUID.randomUUID();
        UUID inst2 = UUID.randomUUID();
        UUID owner = UUID.randomUUID();

        coord.onCustomPlayStart(jb1, inst1, owner, "trk_1", "alb_1", 1, 0L, false);
        coord.onCustomPlayStart(jb2, inst2, owner, "trk_2", "", 0, 0L, false);
        long epoch1Start = coord.currentEpoch(jb1);
        long epoch2Start = coord.currentEpoch(jb2);

        // Insert disc into jb1 -> interrupts ONLY jb1
        Action interrupt = coord.onDiscInsert(
                jb1, "minecraft:music_disc.pigstep", "pigstep", 149_000L, 35_000L, false, 10_000L
        );
        assertEquals(ActionType.INTERRUPT_WITH_EQ, interrupt.type());
        assertEquals(epoch1Start + 1L, interrupt.interruptEpoch());
        assertEquals("minecraft:music_disc.pigstep", interrupt.discSoundId());
        assertEquals(State.DISC_INTERRUPT, coord.getState(jb1).orElseThrow().state());
        // jb2 completely unaffected
        assertEquals(State.CUSTOM_PLAYING, coord.getState(jb2).orElseThrow().state());
        assertEquals(epoch2Start, coord.currentEpoch(jb2));

        // Stale timer with wrong epoch is ignored
        assertEquals(ActionType.NO_OP, coord.onDiscEjectOrEnd(jb1, epoch1Start).type());

        // Eject resumes saved custom track at saved position
        Action resume = coord.onDiscEjectOrEnd(jb1, -1L);
        assertEquals(ActionType.RESUME_CUSTOM, resume.type());
        assertEquals(interrupt.interruptEpoch() + 1L, resume.interruptEpoch());
        assertEquals("trk_1", resume.resumeSnapshot().trackId());
        assertEquals("alb_1", resume.resumeSnapshot().albumId());
        assertEquals(1, resume.resumeSnapshot().albumIndex());
        assertEquals(35_000L, resume.resumeSnapshot().positionMs());
        assertEquals(State.CUSTOM_PLAYING, coord.getState(jb1).orElseThrow().state());

        // Second interrupt followed by natural completion via tick
        Action interrupt2 = coord.onDiscInsert(
                jb1, "minecraft:music_disc.cat", "cat", 5_000L, 60_000L, false, 20_000L
        );
        assertTrue(coord.tick(24_999L).isEmpty());
        List<Action> completed = coord.tick(25_000L);
        assertEquals(1, completed.size());
        assertEquals(ActionType.RESUME_CUSTOM, completed.get(0).type());
        assertEquals(60_000L, completed.get(0).resumeSnapshot().positionMs());
        assertTrue(completed.get(0).interruptEpoch() > interrupt2.interruptEpoch());
    }

    @Test
    void stoppedOrBrokenCustomSessionDoesNotResurrectAfterDiscEnds() {
        VanillaDiscCoordinator coord = new VanillaDiscCoordinator();
        BlockKey key = new BlockKey(UUID.randomUUID(), 1, 64, 1);
        UUID inst = UUID.randomUUID();
        UUID owner = UUID.randomUUID();

        coord.onCustomPlayStart(key, inst, owner, "trk_a", "", 0, 10_000L, false);
        Action interrupted = coord.onDiscInsert(
                key, "minecraft:music_disc.ward", "ward", 10_000L, 12_000L, false, 5_000L
        );
        assertEquals(ActionType.INTERRUPT_WITH_EQ, interrupted.type());

        // Owner explicitly stops custom track while disc is playing
        coord.onCustomPlayStop(key);

        // Disc ends -> MUST transition to IDLE and remove dead entry, NOT resurrect trk_a (JB-27)
        Action ended = coord.onDiscEjectOrEnd(key, -1L);
        assertEquals(ActionType.STOP_TO_IDLE, ended.type());
        assertNull(ended.resumeSnapshot());
        assertTrue(coord.getState(key).isEmpty());
        assertEquals(0, coord.trackedEntryCount());

        // Block break during interrupt also cancels cleanly and removes dead entry (JB-27)
        coord.onCustomPlayStart(key, inst, owner, "trk_b", "", 0, 0L, false);
        coord.onDiscInsert(key, "minecraft:music_disc.13", "13", 10_000L, 3_000L, false, 10_000L);
        assertEquals(1, coord.trackedEntryCount());
        Action broken = coord.onBlockBreakOrInvalidated(key);
        assertEquals(ActionType.STOP_TO_IDLE, broken.type());
        assertTrue(coord.getState(key).isEmpty());
        assertEquals(0, coord.trackedEntryCount());
        assertTrue(coord.tick(999_999L).isEmpty());

        // Stopping custom playback directly also removes dead IDLE entry (JB-27)
        coord.onCustomPlayStart(key, inst, owner, "trk_c", "", 0, 0L, false);
        assertEquals(1, coord.trackedEntryCount());
        coord.onCustomPlayStop(key);
        assertTrue(coord.getState(key).isEmpty());
        assertEquals(0, coord.trackedEntryCount());
    }
}
