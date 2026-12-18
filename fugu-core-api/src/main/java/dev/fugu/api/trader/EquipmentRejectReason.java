package dev.fugu.api.trader;

/**
 * Common equipment-purchase reject reasons shared by all five wire channels (B-238 design §6.1).
 *
 * <p>The same names and meanings are mirrored as an independent type on the Companion client
 * ({@code fugu-companion-client}); server and client must never reinterpret a code. Every value
 * here is a zero-charge rejection unless the surrounding contract explicitly says otherwise (an
 * existing-order conflict preserves the pre-existing order untouched).
 */
public enum EquipmentRejectReason {
    /** Legacy/unknown contract framing (missing {@code contractVersion == 2}, old position numbers). */
    CONTRACT_VERSION_MISMATCH,

    /** Server snapshot is not strict {@code equipmentContractVersion == 2}, or has no usable quote. */
    SERVER_CONTRACT_UNSUPPORTED,

    /** Quote absent, already consumed, revoked, or past its 60-second expiry. */
    QUOTE_REQUIRED_OR_EXPIRED,

    /** Expected price, catalog generation, provider epoch, or view epoch no longer matches. */
    PRICE_OR_GENERATION_MISMATCH,

    /** Option argument invalid or different from the quoted one (e.g. unknown board instrument). */
    OPTION_ARG_MISMATCH,

    /** Player has not face-unlocked the owning trader. */
    TRADER_LOCKED,

    /** Core emergency stop ({@code equipment-shop.purchases-enabled=false}) or provider inactive. */
    PURCHASES_DISABLED,

    /** Ownership/placement eligibility failed (e.g. training-dummy origin union already at the cap). */
    INELIGIBLE_OWNERSHIP_LIMIT,

    /** Core fenced the charge for insufficient funds (canonical tombstone, zero legs). */
    INSUFFICIENT_FUNDS,

    /**
     * An existing non-terminal order for the same quote/request or player+SKU already exists with a
     * different contract. The existing order is preserved verbatim; nothing is charged or overwritten.
     */
    EXISTING_ORDER_CONFLICT
}
