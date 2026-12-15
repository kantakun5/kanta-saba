package dev.fugu.tv.core.protocol;

/**
 * Purchase actions carried by {@code FTC1}. A first purchase deliberately has no
 * {@code tvId}: the TV does not exist yet, so quote/order correlation is by
 * {@code requestId}/{@code stableOrderId} only. Every record validates its
 * correlation ids and numeric contract fields eagerly (non-blank ids,
 * {@code quantity > 0}, non-negative scale/prices).
 */
public sealed interface TvPurchaseAction extends TvClientAction
        permits TvPurchaseAction.RequestQuote, TvPurchaseAction.SubmitOrder, TvPurchaseAction.QueryOrderStatus {

    String requestId();

    String buyerUuid();

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    record RequestQuote(
            String requestId,
            String buyerUuid,
            String skuId,
            int quantity,
            String expectedCurrencyId,
            int expectedCurrencyScale,
            long expectedUnitPriceMinor) implements TvPurchaseAction {
        public RequestQuote {
            requireNonBlank(requestId, "requestId");
            TvStateAnchorFrame.requireUtf8Within(requestId, "requestId", 64);
            requireNonBlank(buyerUuid, "buyerUuid");
            requireNonBlank(skuId, "skuId");
            requireNonBlank(expectedCurrencyId, "expectedCurrencyId");
            if (quantity <= 0) {
                throw new IllegalArgumentException("quantity must be positive");
            }
            if (expectedCurrencyScale < 0) {
                throw new IllegalArgumentException("expectedCurrencyScale must not be negative");
            }
            if (expectedUnitPriceMinor < 0) {
                throw new IllegalArgumentException("expectedUnitPriceMinor must not be negative");
            }
        }
    }

    record SubmitOrder(
            String requestId,
            String buyerUuid,
            String stableOrderId,
            String quoteId,
            String skuId,
            int quantity,
            String currencyId,
            int currencyScale,
            long unitPriceMinor,
            String catalogGeneration,
            String termsFingerprint,
            long quoteExpiresAtEpochMs) implements TvPurchaseAction {
        public SubmitOrder {
            requireNonBlank(requestId, "requestId");
            TvStateAnchorFrame.requireUtf8Within(requestId, "requestId", 64);
            requireNonBlank(buyerUuid, "buyerUuid");
            requireNonBlank(stableOrderId, "stableOrderId");
            requireNonBlank(quoteId, "quoteId");
            requireNonBlank(skuId, "skuId");
            requireNonBlank(currencyId, "currencyId");
            requireNonBlank(catalogGeneration, "catalogGeneration");
            requireNonBlank(termsFingerprint, "termsFingerprint");
            if (quantity <= 0) {
                throw new IllegalArgumentException("quantity must be positive");
            }
            if (currencyScale < 0) {
                throw new IllegalArgumentException("currencyScale must not be negative");
            }
            if (unitPriceMinor < 0) {
                throw new IllegalArgumentException("unitPriceMinor must not be negative");
            }
            if (quoteExpiresAtEpochMs < 0) {
                throw new IllegalArgumentException("quoteExpiresAtEpochMs must not be negative");
            }
        }
    }

    record QueryOrderStatus(
            String requestId,
            String buyerUuid,
            String stableOrderId) implements TvPurchaseAction {
        public QueryOrderStatus {
            requireNonBlank(requestId, "requestId");
            TvStateAnchorFrame.requireUtf8Within(requestId, "requestId", 64);
            requireNonBlank(buyerUuid, "buyerUuid");
            requireNonBlank(stableOrderId, "stableOrderId");
        }
    }
}
