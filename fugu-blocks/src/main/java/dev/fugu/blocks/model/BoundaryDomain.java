package dev.fugu.blocks.model;

/**
 * Durable boundary domains (B-233b design DDL {@code integrity_checkpoints.boundary_domain}).
 * Wire/storage names are the exact enum names.
 */
public enum BoundaryDomain {
    INIT,
    RESTORE,
    WORLD_PHYSICAL,
    DROP,
    BREAK_SCRIPT,
    ORDER_PAYMENT,
    QUOTE_ORDER,
    ASSET_INVENTORY,
    PULSE,
    EXTERNAL_ASSET,
    DRAFT_LIFECYCLE,
    DEF_LIFECYCLE,
    FENCE_GC;

    public String wireName() {
        return name();
    }

    public static BoundaryDomain fromWireName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("boundary domain must not be null");
        }
        for (BoundaryDomain domain : values()) {
            if (domain.name().equals(name)) {
                return domain;
            }
        }
        throw new IllegalArgumentException("unknown boundary domain: " + name);
    }

    /**
     * Domains whose pure-local writes use the one-phase {@code LOCAL_COMMIT} boundary
     * (design 2.2.3); every other write domain must use a two-phase boundary.
     * {@code BREAK_SCRIPT} and {@code DROP} can never use LOCAL_COMMIT.
     */
    public boolean allowsLocalCommit() {
        return this == DRAFT_LIFECYCLE || this == QUOTE_ORDER
                || this == DEF_LIFECYCLE || this == FENCE_GC;
    }
}
