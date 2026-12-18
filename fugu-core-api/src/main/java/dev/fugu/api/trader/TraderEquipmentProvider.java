package dev.fugu.api.trader;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Catalog provider SPI for the six equipment plugins (B-238 design §3.2).
 *
 * <p>Each plugin ({@code FuguLounge}, {@code FuguFishing}, {@code FuguMarket}, {@code
 * FuguPotions}, {@code FuguCooking}, {@code FuguCombat}) implements this interface and registers
 * it in the Bukkit {@code ServicesManager}; {@code TraderEquipmentRegistry} in {@code
 * fugu-villager-bridge} resolves the live snapshot and {@code CoreOperationControlRegistry} mirrors
 * provider epochs, so no plugin ever depends on another plugin's module directly.
 *
 * <p>Catalog rules enforced here: every offer is quantity 1 / bundle 1 at {@code 1..
 * TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR} minor (100% SINK, no discount), and {@code
 * optionArg} is meaningful only for the five market boards (normalized instrument id, {@code ""}
 * for auto-cycle); all other SKUs always use {@code ""}.
 */
public interface TraderEquipmentProvider {

    /** Stable provider plugin id, e.g. {@code "fugu-lounge"}. */
    String providerId();

    /** Owning trader id: {@code blocks}, {@code potion}, {@code food}, or {@code weapons}. */
    String traderId();

    /** Current catalog snapshot. Implementations must return an immutable list. */
    List<EquipmentOffer> catalogOffers();

    /**
     * Eligibility re-check for one SKU (permissions beyond unlock, live config gates, per-player
     * limits the provider owns). The default admits everything; the coordinator still performs the
     * unlock, quote, Core-token, and (for dummies) origin-union checks itself.
     */
    default EligibilityResult checkEligibility(EligibilityRequest request) {
        return EligibilityResult.ok();
    }

    /**
     * Builds the serialized single unit item ({@code ItemStack.serializeAsBytes()}) for Phase A,
     * with every mandatory PDC identity already stamped: the SKU's own keys, {@code
     * fugu:trader_equipment == stableKey}, and — for the training dummy — {@code
     * fugucombat:dummy_origin_id == "order:"+reservedOrderId} supplied via the request. The bytes
     * are verified by {@code MailboxItemPayloadVerifier} before a durable quote exists, so the
     * payload can never change between quote and order.
     */
    byte[] buildUnitItemBytes(BuildUnitItemRequest request);

    /** One catalog row. {@code materialKey} is the canonical namespaced material id. */
    record EquipmentOffer(
            String stableKey,
            String traderId,
            String providerId,
            long priceMinor,
            int bundleAmount,
            int maxOrderQty,
            String materialKey,
            String itemModelOrNull,
            boolean instrumentOptionRequired) {

        public EquipmentOffer {
            stableKey = requireText(stableKey, "stableKey");
            traderId = requireText(traderId, "traderId");
            providerId = requireText(providerId, "providerId");
            if (priceMinor < 1L || priceMinor > TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR) {
                throw new IllegalArgumentException(
                        "priceMinor out of range 1.." + TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR);
            }
            if (bundleAmount != 1 || maxOrderQty != 1) {
                throw new IllegalArgumentException("bundleAmount and maxOrderQty must both be 1");
            }
            materialKey = requireText(materialKey, "materialKey");
        }

        private static String requireText(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
            return value;
        }
    }

    /** Eligibility query issued by the coordinator at Phase A and re-issued at Phase C. */
    record EligibilityRequest(
            UUID playerId, String providerId, String stableKey, String optionArg, String surfaceId) {

        public EligibilityRequest {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(providerId, "providerId");
            Objects.requireNonNull(stableKey, "stableKey");
            optionArg = Objects.requireNonNull(optionArg, "optionArg");
            surfaceId = Objects.requireNonNull(surfaceId, "surfaceId");
        }
    }

    /**
     * Eligibility verdict. {@code eligible == true} requires a null reject reason; a rejection
     * always carries the common {@link EquipmentRejectReason} so every surface renders it identically.
     */
    record EligibilityResult(
            boolean eligible, EquipmentRejectReason rejectReasonOrNull, String detailMessageOrNull) {

        public EligibilityResult {
            if (eligible && rejectReasonOrNull != null) {
                throw new IllegalArgumentException("eligible result must not carry a reject reason");
            }
            if (!eligible && rejectReasonOrNull == null) {
                throw new IllegalArgumentException("rejected result must carry a reject reason");
            }
        }

        public static EligibilityResult ok() {
            return new EligibilityResult(true, null, null);
        }

        public static EligibilityResult rejected(EquipmentRejectReason reason, String detailMessageOrNull) {
            Objects.requireNonNull(reason, "reason");
            return new EligibilityResult(false, reason, detailMessageOrNull);
        }
    }

    /** Unit-item build request for Phase A (see {@link #buildUnitItemBytes}). */
    record BuildUnitItemRequest(String stableKey, String optionArg, String originIdOrEmpty) {

        public BuildUnitItemRequest {
            if (stableKey == null || stableKey.isBlank()) {
                throw new IllegalArgumentException("stableKey must not be blank");
            }
            optionArg = Objects.requireNonNull(optionArg, "optionArg");
            originIdOrEmpty = Objects.requireNonNull(originIdOrEmpty, "originIdOrEmpty");
        }

        public BuildUnitItemRequest(String stableKey, String optionArg) {
            this(stableKey, optionArg, "");
        }
    }
}
