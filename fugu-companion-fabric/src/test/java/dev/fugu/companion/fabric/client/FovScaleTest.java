package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.companion.protocol.FovDegrees;
import org.junit.jupiter.api.Test;

class FovScaleTest {
    @Test
    void wideAndNarrowPassTheVanillaSliderEnds() {
        assertEquals(154f, FovDegrees.scale(110f, 1.4d), 0.001f);
        assertEquals(18f, FovDegrees.scale(30f, 0.6d), 0.001f);
    }

    @Test
    void fovEffectScaleDoesNotZeroThePotion() {
        assertEquals(154f, FovDegrees.scale(110f, 1.4d, 0d), 0.001f);
        assertEquals(18f, FovDegrees.scale(30f, 0.6d, 0d), 0.001f);
        assertEquals(154f, FovDegrees.scale(110f, 1.4d, 1d), 0.001f);
        assertEquals(1.4d, FovDegrees.withoutFovEffectScale(1.4d, 0d), 1.0e-9);
        assertEquals(0.6d, FovDegrees.withoutFovEffectScale(0.6d, 0d), 1.0e-9);
    }

    @Test
    void safetyBoundIsOneToOneHundredSeventyNine() {
        assertEquals(1f, FovDegrees.scale(0.5f, 0.6d));
        assertEquals(179f, FovDegrees.scale(200f, 1.4d));
        assertEquals(150f, FovDegrees.scale(150f, 1.0d));
        assertEquals(1f, FovDegrees.MIN_DEGREES);
        assertEquals(179f, FovDegrees.MAX_DEGREES);
    }
}
