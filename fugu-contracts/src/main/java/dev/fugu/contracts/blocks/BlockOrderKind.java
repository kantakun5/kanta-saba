package dev.fugu.contracts.blocks;

/**
 * The five Block Studio order kinds (B-233b design 3.1/3.2, DDL {@code block_orders}).
 * Wire names are the exact DDL literals.
 */
public enum BlockOrderKind {
    REGISTER_PAID,
    MASS_PRODUCE_COIN,
    MASS_PRODUCE_MATERIAL,
    CATALOG_BUY_PAID,
    CATALOG_BUY_FREE;

    public static BlockOrderKind fromWireName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("orderKind must not be null");
        }
        for (BlockOrderKind kind : values()) {
            if (kind.name().equals(name)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("unknown orderKind: " + name);
    }

    /** Quantity fixed per kind: registration grants 16, every other kind is a stack of 64. */
    public int fixedQuantity() {
        return this == REGISTER_PAID ? 16 : 64;
    }

    /** Only {@code MASS_PRODUCE_MATERIAL} presents/consumes a vanilla base material. */
    public boolean requiresBaseMaterial() {
        return this == MASS_PRODUCE_MATERIAL;
    }
}
