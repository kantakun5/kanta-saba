package dev.fugu.api.entitlement;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Objects;

/**
 * Read-only delivery-proof lookup for one entitlement (B-302 R5-B3). Intended for
 * {@code minion_reward} entitlements; Core verifies the reward axis-1 contract (COMMITTED,
 * source amount 0 with zero legs, player/type {@code minion_reward}, payload hash, exactly one
 * entitlement) before composing the shared axis-2 delivery proof.
 */
public record EntitlementDeliveryLookupRequest(
        EntitlementId entitlementId, PlayerId ownerPlayerId, ControlContext controlContext) {

    public EntitlementDeliveryLookupRequest {
        Objects.requireNonNull(entitlementId, "entitlementId");
        Objects.requireNonNull(ownerPlayerId, "ownerPlayerId");
        Objects.requireNonNull(controlContext, "controlContext");
    }
}
