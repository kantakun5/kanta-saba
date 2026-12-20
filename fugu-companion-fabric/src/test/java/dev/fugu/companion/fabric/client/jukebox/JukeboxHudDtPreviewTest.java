package dev.fugu.companion.fabric.client.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.core.viz.VisualizerLookaheadBuffer;
import org.junit.jupiter.api.Test;

/** B-296 L3: jukebox frame-dt clamp (0.25s) and preview-local visualizer samples. */
class JukeboxHudDtPreviewTest {

    @Test
    void dtClampBoundsAndFallbacks() {
        assertEquals(1.0 / 60.0, JukeboxNowPlayingHud.clampDtSec(0.0));
        assertEquals(1.0 / 60.0, JukeboxNowPlayingHud.clampDtSec(-1.0));
        assertEquals(1.0 / 60.0, JukeboxNowPlayingHud.clampDtSec(Double.NaN));
        assertEquals(1.0 / 60.0, JukeboxNowPlayingHud.clampDtSec(Double.POSITIVE_INFINITY));
        assertEquals(0.016, JukeboxNowPlayingHud.clampDtSec(0.016));
        assertEquals(0.25, JukeboxNowPlayingHud.clampDtSec(0.25));
        assertEquals(0.25, JukeboxNowPlayingHud.clampDtSec(5.0), "suppression gaps clamp to 0.25s");
    }

    @Test
    void previewWaveSamplesAreLocalAndDeterministic() {
        float[] a = JukeboxNowPlayingHud.previewWaveSamples(1000L);
        assertEquals(VisualizerLookaheadBuffer.BAND_COUNT, a.length);
        for (float v : a) {
            assertTrue(v >= 0.24f - 1.0e-6f && v <= 0.92f + 1.0e-6f, "wave sample in range: " + v);
        }
        float first = a[0];
        a[0] = -99.0f;
        float[] b = JukeboxNowPlayingHud.previewWaveSamples(1000L);
        assertEquals(first, b[0], 1.0e-6f, "mutating one preview array must not leak into the next");
    }
}
