package dev.fugu.blocks.order;

import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.Objects;

/**
 * Business rejection of an order/draft operation (B-233b design 3.1/3.2/5.2).
 *
 * <p>Carries the wire {@link CustomBlockErrorCode} plus an optional allowlisted
 * {@code detail} string (for example {@code REQUOTE_REQUIRED},
 * {@code PAID_CATALOG_HOLD_DISABLED_UNPROVED},
 * {@code SELF_PURCHASE_USE_MASS_PRODUCE}). A rejection is thrown before any
 * durable write of the rejected operation; when the caller wraps the service
 * call in {@code BlocksDatabase.inImmediateTransaction}, the transaction rolls
 * back as a whole, so a rejected quote/confirm/delete never leaves partial rows.
 */
public final class OrderRejectedException extends RuntimeException {

    private final CustomBlockErrorCode errorCode;
    private final String detail;

    public OrderRejectedException(CustomBlockErrorCode errorCode, String detail) {
        super(errorCode + (detail == null ? "" : ":" + detail));
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
        this.detail = detail;
    }

    public CustomBlockErrorCode errorCode() {
        return errorCode;
    }

    /** Allowlisted studio-error detail, or {@code null} when none applies. */
    public String detail() {
        return detail;
    }
}
