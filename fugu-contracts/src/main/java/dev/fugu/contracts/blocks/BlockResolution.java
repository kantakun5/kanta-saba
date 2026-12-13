package dev.fugu.contracts.blocks;

/** Per-face texture resolution. The 6-face strip is {@code 6*edge x edge}. */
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

    public int stripWidth() {
        return 6 * edge;
    }

    public int stripHeight() {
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
