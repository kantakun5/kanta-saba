package dev.fugu.map.core.mesh;

/** カスタムブロックオーバーレイの描画レイヤー（B-233 SPI と同義の独立定義）。 */
public enum CustomBlockRenderLayer {
    SOLID(0),
    CUTOUT(1),
    TRANSLUCENT(2);

    private final int ordinalValue;

    CustomBlockRenderLayer(int ordinalValue) {
        this.ordinalValue = ordinalValue;
    }

    /** 伝送用 ordinal（0..2）。 */
    public int ordinalValue() {
        return ordinalValue;
    }

    public static CustomBlockRenderLayer fromOrdinal(int ordinal) {
        for (CustomBlockRenderLayer layer : values()) {
            if (layer.ordinalValue == ordinal) {
                return layer;
            }
        }
        throw new IllegalArgumentException("unknown render layer ordinal: " + ordinal);
    }
}
