package dev.fugu.companion.client.tab;

import java.util.UUID;

/**
 * One row of the vanilla player list as it was actually drawn. Captured from {@code
 * PlayerTabOverlay.extractRenderState} so hover uses the same geometry as the pixels, never a
 * second layout guess.
 */
public record TabRowRect(
        UUID id, String displayName, String plainName, int x, int y, int width, int height) {

    public TabRowRect {
        if (width < 1) {
            width = 1;
        }
        if (height < 1) {
            height = 1;
        }
    }

    public boolean contains(double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    public int right() {
        return x + width;
    }

    public int bottom() {
        return y + height;
    }
}
