package dev.fugu.tv.core.furniture;

/** Physical TV size classes. Width/height are in Minecraft blocks. */
public enum TvSizeType {
    SMALL_1X1(1, 1),
    WIDE_3X2(3, 2),
    THEATER_4X3(4, 3);

    private final int widthBlocks;
    private final int heightBlocks;

    TvSizeType(int widthBlocks, int heightBlocks) {
        this.widthBlocks = widthBlocks;
        this.heightBlocks = heightBlocks;
    }

    public int widthBlocks() {
        return widthBlocks;
    }

    public int heightBlocks() {
        return heightBlocks;
    }

    public TvFurnitureSpec spec() {
        return switch (this) {
            case SMALL_1X1 -> TvFurnitureSpec.SMALL_1X1;
            case WIDE_3X2 -> TvFurnitureSpec.WIDE_3X2;
            case THEATER_4X3 -> TvFurnitureSpec.THEATER_4X3;
        };
    }

    public String skuId() {
        return spec().skuId();
    }
}
