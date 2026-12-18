package dev.fugu.contracts.blocks;

/**
 * The 17 {@code block_orders.order_status} values (B-233b design DDL, section 2.2 table 19).
 * Wire names are the exact DDL literals used by {@code FBS1 order_result}.
 */
public enum BlockOrderStatus {
    CREATED,
    SINK_SUBMITTING,
    MATERIAL_DEBITING,
    HOLD_SUBMITTING,
    HOLD_ACTIVE,
    CAPTURING,
    RELEASING,
    PAID_PENDING_DELIVERY,
    DELIVERING,
    DELIVERED,
    FAILED_PRE_SETTLEMENT,
    CANCELLED_PRE_SETTLEMENT,
    CANCELLED_HOLD_RELEASED,
    COMMIT_UNKNOWN,
    RELEASE_UNKNOWN,
    MATERIAL_DEBIT_UNKNOWN,
    DELIVERY_UNKNOWN;

    public static BlockOrderStatus fromWireName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("orderStatus must not be null");
        }
        for (BlockOrderStatus status : values()) {
            if (status.name().equals(name)) {
                return status;
            }
        }
        throw new IllegalArgumentException("unknown orderStatus: " + name);
    }
}
