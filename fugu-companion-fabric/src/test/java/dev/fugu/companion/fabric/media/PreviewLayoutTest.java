package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class PreviewLayoutTest {

    @Test
    void wideImageIsFittedButSamplesTheWholeTexture() {
        PreviewLayout layout = PreviewLayout.fit(2048, 1152, 960, 540);

        assertEquals(62, layout.x());
        assertEquals(17, layout.y());
        assertEquals(836, layout.width());
        assertEquals(470, layout.height());
        assertEquals(2048, layout.uWidth());
        assertEquals(1152, layout.vHeight());
        assertEquals(2048, layout.textureWidth());
        assertEquals(1152, layout.textureHeight());
    }

    @Test
    void portraitImageKeepsItsWholeSourceAndAspect() {
        PreviewLayout layout = PreviewLayout.fit(1152, 2048, 960, 540);

        assertEquals(348, layout.x());
        assertEquals(17, layout.y());
        assertEquals(264, layout.width());
        assertEquals(470, layout.height());
        assertEquals(1152, layout.uWidth());
        assertEquals(2048, layout.vHeight());
        assertEquals(1152, layout.textureWidth());
        assertEquals(2048, layout.textureHeight());
    }

    @Test
    void smallImageIsNotUpscaled() {
        PreviewLayout layout = PreviewLayout.fit(200, 100, 960, 540);

        assertEquals(380, layout.x());
        assertEquals(202, layout.y());
        assertEquals(200, layout.width());
        assertEquals(100, layout.height());
        assertEquals(200, layout.uWidth());
        assertEquals(100, layout.vHeight());
    }

    @Test
    void sourceSizeNeverEqualsTheFittedDestinationWhenScaled() {
        PreviewLayout layout = PreviewLayout.fit(2048, 1152, 960, 540);

        assertEquals(layout.uWidth(), layout.textureWidth());
        assertEquals(layout.vHeight(), layout.textureHeight());
        assertNotEquals(layout.width(), layout.uWidth());
        assertNotEquals(layout.height(), layout.vHeight());
    }

    @Test
    void degenerateFrameStillProducesOnePixel() {
        PreviewLayout layout = PreviewLayout.fit(0, 0, 960, 540);

        assertEquals(1, layout.width());
        assertEquals(1, layout.height());
        assertEquals(1, layout.uWidth());
        assertEquals(1, layout.vHeight());
        assertEquals(1, layout.textureWidth());
        assertEquals(1, layout.textureHeight());
    }
}
