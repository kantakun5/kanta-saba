package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HuntPhaseTest {
    @Test
    void thresholds() {
        assertEquals(HuntPhase.ONE, HuntPhase.of(1.0));
        assertEquals(HuntPhase.ONE, HuntPhase.of(0.71));
        assertEquals(HuntPhase.TWO, HuntPhase.of(0.70));
        assertEquals(HuntPhase.TWO, HuntPhase.of(0.41));
        assertEquals(HuntPhase.THREE, HuntPhase.of(0.40));
        assertEquals(HuntPhase.THREE, HuntPhase.of(0.01));
    }

    @Test
    void laterPhasesRecoverFaster() {
        assertEquals(3_500, HuntPhase.ONE.recoverMs());
        assertEquals(2_000, HuntPhase.THREE.recoverMs());
        assertEquals(4, HuntPhase.ONE.waveSize());
    }
}
