package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HuntMoveTest {
    @Test
    void phaseGatesThePool() {
        assertEquals(2, HuntMove.pooledCount(HuntPhase.ONE));
        assertEquals(3, HuntMove.pooledCount(HuntPhase.TWO));
        assertEquals(4, HuntMove.pooledCount(HuntPhase.THREE));
        assertTrue(HuntMove.BEAM.unlocked(HuntPhase.TWO));
        assertFalse(HuntMove.BEAM.unlocked(HuntPhase.ONE));
        assertTrue(HuntMove.COMBO.unlocked(HuntPhase.THREE));
        assertFalse(HuntMove.COMBO.unlocked(HuntPhase.TWO));
        assertEquals(HuntCues.SPIN, HuntMove.SPIN.cue());
        assertEquals(34L, HuntMove.SLASH.clipTicks());
        assertEquals(75L, HuntMove.COMBO.clipTicks());
    }

    @Test
    void pickStaysInsidePhase() {
        java.util.random.RandomGenerator rng = java.util.random.RandomGenerator.getDefault();
        for (int i = 0; i < 40; i++) {
            HuntMove move = HuntMove.pick(HuntPhase.ONE, rng);
            assertTrue(move.unlocked(HuntPhase.ONE));
            assertTrue(move == HuntMove.SLASH || move == HuntMove.SPIN);
        }
    }
}
