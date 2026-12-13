package dev.fugu.map.core.mesh;

/**
 * メッシュ用ブロック方向。id は仕様どおり
 * NORTH=0, SOUTH=1, EAST=2, WEST=3, UP=4, DOWN=5。
 */
public enum MeshBlockFacing {
    NORTH(0, 0, 0, -1),
    SOUTH(1, 0, 0, 1),
    EAST(2, 1, 0, 0),
    WEST(3, -1, 0, 0),
    UP(4, 0, 1, 0),
    DOWN(5, 0, -1, 0);

    private final int id;
    private final int dx;
    private final int dy;
    private final int dz;

    MeshBlockFacing(int id, int dx, int dy, int dz) {
        this.id = id;
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
    }

    public int id() {
        return id;
    }

    public int dx() {
        return dx;
    }

    public int dy() {
        return dy;
    }

    public int dz() {
        return dz;
    }

    public MeshBlockFacing opposite() {
        return switch (this) {
            case NORTH -> SOUTH;
            case SOUTH -> NORTH;
            case EAST -> WEST;
            case WEST -> EAST;
            case UP -> DOWN;
            case DOWN -> UP;
        };
    }

    public static MeshBlockFacing fromId(int id) {
        for (MeshBlockFacing facing : values()) {
            if (facing.id == id) {
                return facing;
            }
        }
        throw new IllegalArgumentException("unknown facing id: " + id);
    }

    /**
     * B-233 6 面ストリップ内の正規索引。
     * ストリップ順序 (+Y, -Y, -Z, +Z, -X, +X) に対応し
     * UP=0, DOWN=1, NORTH=2, SOUTH=3, WEST=4, EAST=5 を返す。
     */
    public int canonicalStripIndex() {
        return switch (this) {
            case UP -> 0;
            case DOWN -> 1;
            case NORTH -> 2;
            case SOUTH -> 3;
            case WEST -> 4;
            case EAST -> 5;
        };
    }

    /** 水平方向か（Y 軸に平行でないか）。 */
    public boolean isHorizontal() {
        return this != UP && this != DOWN;
    }

    public boolean isVertical() {
        return this == UP || this == DOWN;
    }
}
