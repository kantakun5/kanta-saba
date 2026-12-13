package dev.fugu.tv.core.purchase;

import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Strict quote/order reconciliation for the B-238 common contract (candidate for
 * Wave 2 agreement; no TV-specific purchase S2C magic exists).
 *
 * <p>Quote identity/correlation mismatches are suppressed without display, stale or
 * contract mismatches are rejected with no charge, and once an order reaches a
 * terminal outcome a late non-terminal response never rolls it back while a
 * conflicting terminal outcome is routed to reconciliation instead of adoption.</p>
 */
public final class TvPurchaseReconciler {

    public enum QuoteEvaluation {
        ACCEPT,
        SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
        REJECT_STALE_OR_MISMATCH_NO_CHARGE
    }

    public enum OrderEvaluation {
        ACCEPTED_TERMINAL,
        KEEP_POLLING_SAME_ORDER_ID,
        IGNORE_LATE_NON_TERMINAL,
        IDEMPOTENT_TERMINAL_CONFIRMED,
        CONFLICT_TERMINAL_RECONCILE_REQUIRED,
        SUPPRESS_UNAUTHORIZED_OR_MISMATCH
    }

    private static final class OrderState {
        private final TvImmutableOrderRecord record;
        private final Set<String> validRequestIds = new LinkedHashSet<>();
        private TvOrderOutcome terminalOutcome;
        private TvOrderOutcome lastOutcome;

        private OrderState(TvImmutableOrderRecord record) {
            this.record = record;
            if (record.submitRequestId() != null && !record.submitRequestId().isBlank()) {
                validRequestIds.add(record.submitRequestId());
            }
        }
    }

    private final Map<String, OrderState> orders = new HashMap<>();
    private final String expectedCatalogGeneration;
    private final String expectedTermsFingerprint;

    public TvPurchaseReconciler() {
        this(null, null);
    }

    public TvPurchaseReconciler(String expectedCatalogGeneration, String expectedTermsFingerprint) {
        this.expectedCatalogGeneration = expectedCatalogGeneration;
        this.expectedTermsFingerprint = expectedTermsFingerprint;
    }

    // ---- quote ----

    public QuoteEvaluation evaluateQuote(TvQuoteRequestContext context, TvQuoteResponse response,
            long nowEpochMs) {
        if (context == null || response == null) {
            return QuoteEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH;
        }
        if (isBlank(context.buyerUuid()) || isBlank(response.buyerUuid())
                || !context.buyerUuid().equals(response.buyerUuid())
                || isBlank(context.requestId()) || isBlank(response.requestId())
                || !context.requestId().equals(response.requestId())) {
            return QuoteEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH;
        }
        Optional<TvFurnitureSpec> spec = TvFurnitureSpec.fromSkuId(response.skuId());
        if (spec.isEmpty()) {
            return QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE;
        }
        long expectedUnitMinor;
        try {
            expectedUnitMinor = spec.get().priceMinorForScale(response.currencyScale());
        } catch (IllegalArgumentException | ArithmeticException e) {
            return QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE;
        }
        boolean staleOrMismatch = !TvFurnitureSpec.PROVIDER_ID.equals(response.providerId())
                || !TvFurnitureSpec.PROVIDER_ID.equals(context.providerId())
                || !TvFurnitureSpec.ASSIGNED_TRADER_ID.equals(response.traderId())
                || !TvFurnitureSpec.ASSIGNED_TRADER_ID.equals(context.traderId())
                || !response.skuId().equals(context.skuId())
                || response.quantity() <= 0
                || response.quantity() != context.quantity()
                || !TvFurnitureSpec.CURRENCY_ID.equals(response.currencyId())
                || !TvFurnitureSpec.CURRENCY_ID.equals(context.expectedCurrencyId())
                || response.currencyScale() != context.expectedCurrencyScale()
                || response.unitPriceMinor() != context.expectedUnitPriceMinor()
                || response.unitPriceMinor() != expectedUnitMinor
                || isBlank(response.catalogGeneration())
                || isBlank(response.termsFingerprint())
                || isBlank(response.quoteId())
                || !(nowEpochMs < response.expiresAtEpochMs())
                || !response.unlocked();
        if (staleOrMismatch) {
            return QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE;
        }
        if ((expectedCatalogGeneration != null && !expectedCatalogGeneration.equals(response.catalogGeneration()))
                || (expectedTermsFingerprint != null
                        && !expectedTermsFingerprint.equals(response.termsFingerprint()))) {
            return QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE;
        }
        return QuoteEvaluation.ACCEPT;
    }

    public static QuoteEvaluation evaluateQuoteStatic(TvQuoteRequestContext context, TvQuoteResponse response,
            long nowEpochMs) {
        return new TvPurchaseReconciler().evaluateQuote(context, response, nowEpochMs);
    }

    // ---- immutable orders ----

    public void registerImmutableOrder(TvImmutableOrderRecord record) {
        if (record == null || isBlank(record.stableOrderId())) {
            throw new IllegalArgumentException("An immutable order record with a stableOrderId is required");
        }
        OrderState existing = orders.get(record.stableOrderId());
        if (existing != null) {
            if (!existing.record.equals(record)) {
                throw new IllegalStateException(
                        "A different immutable record already exists for stableOrderId " + record.stableOrderId());
            }
            return;
        }
        orders.put(record.stableOrderId(), new OrderState(record));
    }

    public void registerOrderRecord(TvImmutableOrderRecord record) {
        registerImmutableOrder(record);
    }

    public void registerImmutableOrderRecord(TvImmutableOrderRecord record) {
        registerImmutableOrder(record);
    }

    /**
     * Registers an additional valid correlation id for status queries of an existing
     * order. The {@code stableOrderId} never changes. Returns false for unknown orders.
     */
    public boolean registerQueryRequestId(String stableOrderId, String queryRequestId) {
        if (isBlank(stableOrderId) || isBlank(queryRequestId)) {
            return false;
        }
        OrderState state = orders.get(stableOrderId);
        if (state == null) {
            return false;
        }
        state.validRequestIds.add(queryRequestId);
        return true;
    }

    public boolean hasOrder(String stableOrderId) {
        return stableOrderId != null && orders.containsKey(stableOrderId);
    }

    public Optional<TvOrderOutcome> terminalOutcomeFor(String stableOrderId) {
        OrderState state = stableOrderId == null ? null : orders.get(stableOrderId);
        return state == null ? Optional.empty() : Optional.ofNullable(state.terminalOutcome);
    }

    public Optional<TvOrderOutcome> lastOutcomeFor(String stableOrderId) {
        OrderState state = stableOrderId == null ? null : orders.get(stableOrderId);
        return state == null ? Optional.empty() : Optional.ofNullable(state.lastOutcome);
    }

    // ---- order status ----

    public OrderEvaluation evaluateOrderStatus(TvOrderStatusResponse response) {
        if (response == null || isBlank(response.stableOrderId()) || response.outcome() == null) {
            return OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH;
        }
        OrderState state = orders.get(response.stableOrderId());
        if (state == null) {
            return OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH;
        }
        TvImmutableOrderRecord record = state.record;
        if (!record.buyerUuid().equals(response.buyerUuid())
                || isBlank(response.requestId())
                || !state.validRequestIds.contains(response.requestId())) {
            return OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH;
        }
        boolean contractMismatch = !record.providerId().equals(response.providerId())
                || !record.traderId().equals(response.traderId())
                || !record.skuId().equals(response.skuId())
                || record.quantity() != response.quantity()
                || !record.currencyId().equals(response.currencyId())
                || record.currencyScale() != response.currencyScale()
                || record.quotedUnitPriceMinor() != response.unitPriceMinor()
                || !record.catalogGeneration().equals(response.catalogGeneration())
                || !record.termsFingerprint().equals(response.termsFingerprint())
                || !record.quoteId().equals(response.quoteId());
        if (contractMismatch) {
            return OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH;
        }

        if (state.terminalOutcome != null) {
            if (response.outcome().isTerminal()) {
                return response.outcome() == state.terminalOutcome
                        ? OrderEvaluation.IDEMPOTENT_TERMINAL_CONFIRMED
                        : OrderEvaluation.CONFLICT_TERMINAL_RECONCILE_REQUIRED;
            }
            return OrderEvaluation.IGNORE_LATE_NON_TERMINAL;
        }
        state.lastOutcome = response.outcome();
        if (response.outcome().isTerminal()) {
            state.terminalOutcome = response.outcome();
            return OrderEvaluation.ACCEPTED_TERMINAL;
        }
        return OrderEvaluation.KEEP_POLLING_SAME_ORDER_ID;
    }

    public OrderEvaluation evaluateOrderStatus(TvOrderStatusResponse response, long nowEpochMs) {
        // Expiry does not change terminal-state protection; polling with the same id continues.
        return evaluateOrderStatus(response);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
