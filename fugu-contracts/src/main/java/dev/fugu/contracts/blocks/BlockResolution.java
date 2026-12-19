package dev.fugu.contracts.blocks;

/**
 * Material tile resolution. Each material's procedural texture tile is
 * {@code edge x edge} pixels ({@code edge} is 16, 32 or 64). The same choice remains the
 * registration pricing tier; it is no longer a 6-face strip dimension.
 */
public enum BlockResolution {
    R16(16),
    R32(32),
    R64(64);

    private final int edge;

    BlockResolution(int edge) {
        this.edge = edge;
    }

    public int edge() {
        return edge;
    }

    public static BlockResolution fromEdge(int edge) {
        for (BlockResolution resolution : values()) {
            if (resolution.edge == edge) {
                return resolution;
            }
        }
        throw new IllegalArgumentException("unsupported BlockResolution edge: " + edge);
    }
}
