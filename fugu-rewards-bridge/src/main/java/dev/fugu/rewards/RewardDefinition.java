package dev.fugu.rewards;

import java.util.Objects;

/**
 * Versioned reward definition snapshot used at grant time (immutable after construction).
 */
public record RewardDefinition(
        String definitionId,
        int definitionVersion,
        String currencyId,
        long currencyAmountMinor,
        String itemEntitlementType,
        String itemEntitlementPayloadJson) {

    public RewardDefinition {
        Objects.requireNonNull(definitionId, "definitionId");
        if (definitionVersion < 1) {
            throw new IllegalArgumentException("definitionVersion must be >= 1");
        }
        Objects.requireNonNull(currencyId, "currencyId");
        if (currencyAmountMinor < 0L) {
            throw new IllegalArgumentException("currencyAmountMinor must be >= 0");
        }
        Objects.requireNonNull(itemEntitlementType, "itemEntitlementType");
        Objects.requireNonNull(itemEntitlementPayloadJson, "itemEntitlementPayloadJson");
    }
}
