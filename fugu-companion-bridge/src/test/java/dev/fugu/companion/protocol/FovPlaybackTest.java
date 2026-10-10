package dev.fugu.companion.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FovPlaybackTest {
    @Test
    void easesInHoldsAndReturnsWithoutReset() {
        FovPlayback playback = new FovPlayback();
        playback.accept(new FovS2C(1.4d, 10, 20, 10), 0, true, false);
        assertEquals(1.0d, playback.multiplierAt(0, true, false), 1.0e-9);
        assertEquals(1.2d, playback.multiplierAt(5, true, false), 1.0e-9);
        assertEquals(1.4d, playback.multiplierAt(15, true, false), 1.0e-9);
        assertEquals(1.0d, playback.multiplierAt(40, true, false), 1.0e-9);
        assertEquals(1.0d, playback.multiplierAt(80, true, false), 1.0e-9);
    }

    @Test
    void resetFadesBackToOne() {
        FovPlayback playback = new FovPlayback();
        playback.accept(new FovS2C(1.4d, 0, 100, 10), 0, true, false);
        assertEquals(1.4d, playback.multiplierAt(20, true, false), 1.0e-9);
        playback.accept(new FovS2C(1.0d, 0, 0, 10), 20, true, false);
        assertEquals(1.4d, playback.multiplierAt(20, true, false), 1.0e-9);
        assertEquals(1.2d, playback.multiplierAt(25, true, false), 1.0e-9);
        assertEquals(1.0d, playback.multiplierAt(30, true, false), 1.0e-9);
    }

    @Test
    void reduceMotionHalvesDeviationAndDoublesFades() {
        FovPlayback playback = new FovPlayback();
        playback.accept(new FovS2C(1.4d, 10, 20, 10), 0, true, true);
        assertEquals(1.1d, playback.multiplierAt(10, true, true), 1.0e-9);
        assertEquals(1.2d, playback.multiplierAt(20, true, true), 1.0e-9);

        FovPlayback narrow = new FovPlayback();
        narrow.accept(new FovS2C(0.6d, 0, 10, 0), 0, true, true);
        assertEquals(0.8d, narrow.multiplierAt(1, true, true), 1.0e-9);
    }

    @Test
    void optOutIgnoresAndHides() {
        FovPlayback playback = new FovPlayback();
        playback.accept(new FovS2C(0.6d, 0, 10, 0), 0, false, false);
        assertEquals(1.0d, playback.multiplierAt(1, true, false), 1.0e-9);

        playback.accept(new FovS2C(1.4d, 0, 10, 0), 0, true, false);
        assertEquals(1.0d, playback.multiplierAt(1, false, false), 1.0e-9);
        playback.clear();
        assertEquals(1.0d, playback.multiplierAt(1, true, false), 1.0e-9);
    }

    @Test
    void degreesClampOnlyWhileMultiplierDiffersFromOne() {
        assertEquals(98f, FovDegrees.scale(70f, 1.4d), 0.05f);
        assertEquals(110f, FovDegrees.scale(110f, 1.4d));
        assertEquals(30f, FovDegrees.scale(30f, 0.6d));
        assertEquals(150f, FovDegrees.scale(150f, 1.0d));
        assertTrue(FovDegrees.scale(70f, 0.6d) >= FovDegrees.MIN_DEGREES);
    }
}
