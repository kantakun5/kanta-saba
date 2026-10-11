package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SilentHornTest {
    @Test
    void tinyInstrumentRangeAndDurationAreSilentAndHaveNoCooldownTicks() {
        assertTrue(SilentHorn.clientVolumeUnderflowsToZero());
        assertTrue(SilentHorn.cooldownTicksFloorToZero());
        assertTrue(SilentHorn.RANGE > 0.0f);
        assertTrue(SilentHorn.DURATION > 0.0f);
        assertTrue(SilentHorn.isSilentKey("fugu:silent_horn"));
    }
}
