package dev.fugu.api.entitlement;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Objects;

/**
 * Read-only lookup of a {@code minion_reward} entitlement by its permanent idempotency key
 * (B-302 R4-B/R5-B4). The key embeds the owner UUID and milestone stage:
 * {@code minion-milestone-v1-<ownerUUID>-<stage 1..10>}.
 */
public record RewardKeyLookupRequest(
        PlayerId ownerPlayerId, IdempotencyKey idempotencyKey, ControlContext controlContext) {

    public RewardKeyLookupRequest {
        Objects.requireNonNull(ownerPlayerId, "ownerPlayerId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(controlContext, "controlContext");
    }
}
