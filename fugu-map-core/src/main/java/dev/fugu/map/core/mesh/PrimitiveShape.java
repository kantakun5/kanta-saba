package dev.fugu.map.core.mesh;

/** {@link BlockRenderCategory#PRIMITIVE_SHAPE} セル用の簡易プリミティブ形状。 */
public enum PrimitiveShape {
    NONE,
    SLAB_BOTTOM,
    SLAB_TOP,
    STAIR,
    FENCE,
    GLASS_PANE;

    public boolean isNone() {
        return this == NONE;
    }
}
