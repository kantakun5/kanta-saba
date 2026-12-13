package dev.fugu.map.core.mesh;

/**
 * ブロックセルの描画区分。
 *
 * <p>{@link #FULL_OPAQUE} のみが隣接面カリングで面を隠し、{@link #TRANSLUCENT} は
 * 半透明パスで同種隣接面をカリングする。</p>
 */
public enum BlockRenderCategory {
    AIR,
    FULL_OPAQUE,
    PRIMITIVE_SHAPE,
    CROSS_QUAD,
    TRANSLUCENT;

    public boolean isAir() {
        return this == AIR;
    }

    public boolean isFullOpaque() {
        return this == FULL_OPAQUE;
    }

    /** 隣接セルの露出面を隠す（カリングする）区分か。 */
    public boolean occludesFaces() {
        return this == FULL_OPAQUE;
    }

    public boolean isTranslucent() {
        return this == TRANSLUCENT;
    }

    public boolean isPrimitiveShape() {
        return this == PRIMITIVE_SHAPE;
    }

    public boolean isCrossQuad() {
        return this == CROSS_QUAD;
    }
}
