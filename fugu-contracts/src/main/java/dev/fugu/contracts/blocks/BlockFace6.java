package dev.fugu.contracts.blocks;

/** The six block faces in the fixed strip order used by Block Studio (UP=0 .. WEST=5). */
public enum BlockFace6 {
    UP(0),
    DOWN(1),
    NORTH(2),
    SOUTH(3),
    EAST(4),
    WEST(5);

    private final int index;

    BlockFace6(int index) {
        this.index = index;
    }

    public int index() {
        return index;
    }

    /** Fixed strip order: UP, DOWN, NORTH, SOUTH, EAST, WEST. */
    public static BlockFace6[] stripOrder() {
        return new BlockFace6[] {UP, DOWN, NORTH, SOUTH, EAST, WEST};
    }

    public static BlockFace6 fromIndex(int index) {
        for (BlockFace6 face : values()) {
            if (face.index == index) {
                return face;
            }
        }
        throw new IllegalArgumentException("unknown BlockFace6 index: " + index);
    }

    public static BlockFace6 fromWireName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("BlockFace6 name must not be null");
        }
        for (BlockFace6 face : values()) {
            if (face.name().equals(name)) {
                return face;
            }
        }
        throw new IllegalArgumentException("unknown BlockFace6: " + name);
    }
}
