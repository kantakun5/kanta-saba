package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HuntChogathMoveTest {
    @Test
    void phasesUnlockArts() {
        assertTrue(HuntChogathMove.RUPTURE.unlocked(HuntPhase.ONE));
        assertTrue(HuntChogathMove.SPIKES.unlocked(HuntPhase.ONE));
        assertFalse(HuntChogathMove.SCREAM.unlocked(HuntPhase.ONE));
        assertTrue(HuntChogathMove.SCREAM.unlocked(HuntPhase.TWO));
        assertFalse(HuntChogathMove.FEAST.unlocked(HuntPhase.TWO));
        assertTrue(HuntChogathMove.FEAST.unlocked(HuntPhase.THREE));
        assertEquals(25L, HuntChogathMove.RUPTURE.clipTicks());
        assertEquals(38L, HuntChogathMove.SPIKES.clipTicks());
        assertEquals(58L, HuntChogathMove.SCREAM.clipTicks());
        assertEquals(50L, HuntChogathMove.FEAST.clipTicks());
        assertEquals("rupture", HuntCues.RUPTURE.clip());
        assertEquals("vorpalSpikes", HuntCues.SPIKES.clip());
        assertEquals("feralScream", HuntCues.SCREAM.clip());
        assertEquals("feast", HuntCues.FEAST.clip());
        assertEquals("death", HuntCues.DEFEAT.clip());
        assertFalse(HuntCues.DEFEAT.holdLast());
        assertTrue(HuntKitKind.CHOGATH.hasDefeatClip());
        assertFalse(HuntKitKind.NIKILLUM.hasDefeatClip());
        assertEquals(70L, HuntKitKind.CHOGATH.defeatTicks());
        assertEquals(HuntKitKind.CHOGATH, HuntKitKind.parse("chogath").orElseThrow());
        assertEquals(HuntKitKind.NIKILLUM, HuntKitKind.parse("nikillum").orElseThrow());
    }
}
