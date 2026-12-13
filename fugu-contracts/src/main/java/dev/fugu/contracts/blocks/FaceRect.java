package dev.fugu.contracts.blocks;

import java.util.Objects;

/** Inclusive rectangle on one face: {@code x0..x1} x {@code y0..y1}. */
public record FaceRect(BlockFace6 face, int x0, int y0, int x1, int y1) {

    public FaceRect {
        Objects.requireNonNull(face, "face");
        if (x0 < 0 || y0 < 0) {
            throw new IllegalArgumentException("FaceRect origin must be >= 0");
        }
        if (x1 < x0 || y1 < y0) {
            throw new IllegalArgumentException("FaceRect end must be >= start");
        }
    }

    public int width() {
        return x1 - x0 + 1;
    }

    public int height() {
        return y1 - y0 + 1;
    }

    public void validateFor(BlockResolution resolution) {
        Objects.requireNonNull(resolution, "resolution");
        int edge = resolution.edge();
        if (x1 >= edge || y1 >= edge) {
            throw new IllegalArgumentException(
                    "FaceRect exceeds " + resolution + " edge " + edge + ": " + this);
        }
    }

    public boolean isValidFor(BlockResolution resolution) {
        try {
            validateFor(resolution);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
