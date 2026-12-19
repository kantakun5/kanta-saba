package dev.fugu.api.operation;

/**
 * Strictly separated authorization scopes for {@link AuthorizedOperationToken} (B-238 design §3.1).
 *
 * <p>A token minted for one scope must never be accepted by an API of another scope: charge tokens
 * cannot abort, abort tokens cannot charge or grant entitlements, and migration tokens are valid
 * only for the legacy-lounge migration endpoint.
 */
public enum OperationAuthScope {
    /**
     * New sink charge + entitlement creation. Issuable only to {@code FuguVillagerBridge} while
     * equipment purchases are globally enabled and the provider is active at the expected epoch.
     * Invalidated immediately by the emergency stop switch, provider deregistration, or any epoch
     * change.
     */
    CHARGE_NEW_PURCHASE,

    /**
     * Tombstone-only authority for an already fixed contract: records the canonical {@code
     * ABORTED_FENCED} tombstone without charging or granting anything. Stays valid while purchases
     * are stopped or the provider is deregistered, and during MAINTENANCE. Never accepted by any
     * charge or entitlement-granting API.
     */
    ABORT_EXISTING_CONTRACT,

    /**
     * Legacy-lounge migration entitlement creation only. Issuable only to {@code FuguLounge} for an
     * administrator-confirmed migration of an already-paid legacy purchase.
     */
    LEGACY_MIGRATION_ENTITLEMENT
}
