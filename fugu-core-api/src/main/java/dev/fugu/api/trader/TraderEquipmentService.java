package dev.fugu.api.trader;

import dev.fugu.contracts.control.ControlContext;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Common equipment quote/order facade (B-238 design §3.2, §4.2).
 *
 * <p>Implemented by {@code EquipmentOrderCoordinator} in {@code fugu-villager-bridge} and
 * registered in the Bukkit {@code ServicesManager}, so dedicated UIs and two-step commands in every
 * provider plugin can quote and purchase through {@code fugu-core-api} alone — no direct module
 * dependency on the villager bridge. All methods fail closed when the service or Core is absent,
 * and every new method is {@code default} (throwing {@link UnsupportedOperationException} when
 * unimplemented) to keep out-of-scope test doubles compiling.
 */
public interface TraderEquipmentService {

    /** Common equipment price ceiling in minor units (10,000,000 C), display and purchase alike. */
    long MAX_EQUIPMENT_PRICE_MINOR = 1_000_000_000L;

    /** Strict wire contract version required on both ends (design §6.1); unknown future versions are not v2. */
    int EQUIPMENT_CONTRACT_VERSION = 2;

    /**
     * Revokes every unconsumed quote of one provider (catalog reload): in-memory lock first, Core
     * provider-epoch bump via {@code OperationAuthorizationService.invalidateProvider}, then the
     * durable {@code revoked=1} sweep.
     */
    default void invalidateCatalogForProvider(String providerId) {
        throw new UnsupportedOperationException("invalidateCatalogForProvider");
    }

    /** Phase A: validates the live catalog/unlock/eligibility/price and durably issues a 60s single-use quote. */
    default CompletableFuture<EquipmentQuoteResult> createEquipmentQuoteAsync(EquipmentQuoteRequest req) {
        throw new UnsupportedOperationException("createEquipmentQuoteAsync");
    }

    /** Phase B–D: consumes the quote into a durable order and submits the Core 1-TX sink+entitlement. */
    default CompletableFuture<EquipmentPurchaseResult> commitEquipmentPurchaseAsync(EquipmentPurchaseRequest req) {
        throw new UnsupportedOperationException("commitEquipmentPurchaseAsync");
    }

    /**
     * Origin keys {@code "order:<orderId>"} of this player's non-terminal equipment orders
     * (design §2.1 source 4). Used by the training-dummy ownership union; the dummy provider reads
     * it through this SPI instead of depending on the villager bridge.
     */
    default CompletableFuture<Set<String>> listInFlightDummyOrderOriginKeysAsync(UUID ownerId) {
        throw new UnsupportedOperationException("listInFlightDummyOrderOriginKeysAsync");
    }

    /** Phase A quote request; {@code surfaceId} identifies the calling UI ({@code shop}, {@code lounge}, …). */
    record EquipmentQuoteRequest(
            UUID playerId,
            String providerId,
            String stableKey,
            String optionArg,
            String surfaceId,
            long connectionEpoch,
            long viewEpoch,
            ControlContext controlContext) {

        public EquipmentQuoteRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(providerId, "providerId");
            Objects.requireNonNull(stableKey, "stableKey");
            optionArg = Objects.requireNonNull(optionArg, "optionArg");
            Objects.requireNonNull(surfaceId, "surfaceId");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /** Phase A quote verdict. A successful quote is durable and single-use (60s TTL). */
    record EquipmentQuoteResult(
            boolean ok,
            EquipmentRejectReason rejectReasonOrNull,
            String quoteIdOrNull,
            long priceMinor,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            String expiresAtUtcOrNull) {

        public EquipmentQuoteResult {
            if (ok && rejectReasonOrNull != null) {
                throw new IllegalArgumentException("successful quote must not carry a reject reason");
            }
            if (!ok && rejectReasonOrNull == null) {
                throw new IllegalArgumentException("rejected quote must carry a reject reason");
            }
        }

        public static EquipmentQuoteResult ok(
                String quoteId,
                long priceMinor,
                long catalogGeneration,
                long providerRegEpoch,
                long viewEpoch,
                String expiresAtUtc) {
            Objects.requireNonNull(quoteId, "quoteId");
            Objects.requireNonNull(expiresAtUtc, "expiresAtUtc");
            return new EquipmentQuoteResult(
                    true, null, quoteId, priceMinor, catalogGeneration, providerRegEpoch, viewEpoch, expiresAtUtc);
        }

        public static EquipmentQuoteResult rejected(
                EquipmentRejectReason reason,
                long priceMinor,
                long catalogGeneration,
                long providerRegEpoch,
                long viewEpoch) {
            Objects.requireNonNull(reason, "reason");
            return new EquipmentQuoteResult(
                    false, reason, null, priceMinor, catalogGeneration, providerRegEpoch, viewEpoch, null);
        }
    }

    /** Phase B purchase request; {@code orderOpId} is the stable client request id for replay safety. */
    record EquipmentPurchaseRequest(
            UUID playerId,
            String quoteId,
            String orderOpId,
            String optionArg,
            String surfaceId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch,
            long connectionEpoch,
            ControlContext controlContext) {

        public EquipmentPurchaseRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(quoteId, "quoteId");
            Objects.requireNonNull(orderOpId, "orderOpId");
            optionArg = Objects.requireNonNull(optionArg, "optionArg");
            Objects.requireNonNull(surfaceId, "surfaceId");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /**
     * Phase B–D purchase verdict. {@code outcomeCode} is always present (e.g. {@code COMPLETED},
     * {@code RECONCILING}) so surfaces can render accepted-then-fenced and held states without
     * collapsing them into a plain rejection.
     */
    record EquipmentPurchaseResult(
            boolean ok,
            EquipmentRejectReason rejectReasonOrNull,
            String orderIdOrNull,
            String coreOperationIdOrNull,
            String entitlementIdOrNull,
            String outcomeCode) {

        public EquipmentPurchaseResult {
            if (ok && rejectReasonOrNull != null) {
                throw new IllegalArgumentException("successful purchase must not carry a reject reason");
            }
            if (!ok && rejectReasonOrNull == null) {
                throw new IllegalArgumentException("rejected purchase must carry a reject reason");
            }
            if (outcomeCode == null || outcomeCode.isBlank()) {
                throw new IllegalArgumentException("outcomeCode must not be blank");
            }
        }

        public static EquipmentPurchaseResult ok(
                String orderId, String coreOperationId, String entitlementId, String outcomeCode) {
            Objects.requireNonNull(orderId, "orderId");
            Objects.requireNonNull(coreOperationId, "coreOperationId");
            Objects.requireNonNull(entitlementId, "entitlementId");
            return new EquipmentPurchaseResult(
                    true, null, orderId, coreOperationId, entitlementId, outcomeCode);
        }

        public static EquipmentPurchaseResult rejected(EquipmentRejectReason reason, String outcomeCode) {
            Objects.requireNonNull(reason, "reason");
            return new EquipmentPurchaseResult(false, reason, null, null, null, outcomeCode);
        }
    }
}
