package dev.fugu.tv.core.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import org.junit.jupiter.api.Test;

class TvPurchaseReconcilerTest {
    private static final String BUYER = "123e4567-e89b-12d3-a456-426614174000";
    private static final String SKU = "fugu_tv:tv_small_1x1";
    private static final long NOW = 1_700_000_000_000L;

    private static TvQuoteRequestContext context() {
        return new TvQuoteRequestContext(BUYER, "req-1", "fugu_tv", "blocks", SKU, 1, "fugu_coin", 2, 500_000L);
    }

    private static TvQuoteResponse quote() {
        return new TvQuoteResponse(BUYER, "req-1", "fugu_tv", "blocks", SKU, 1, "fugu_coin", 2, 500_000L,
                "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
    }

    private static TvImmutableOrderRecord orderRecord() {
        return new TvImmutableOrderRecord(BUYER, "order-1", "submit-1", "fugu_tv", "blocks", SKU, 1, "fugu_coin", 2,
                500_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L);
    }

    private static TvOrderStatusResponse status(String requestId, TvOrderOutcome outcome) {
        return status(requestId, outcome, SKU, 500_000L, "fingerprint-1", BUYER);
    }

    private static TvOrderStatusResponse status(String requestId, TvOrderOutcome outcome, String sku,
            long unitMinor, String fingerprint, String buyer) {
        return new TvOrderStatusResponse(buyer, requestId, "order-1", "fugu_tv", "blocks", sku, 1, "fugu_coin", 2,
                unitMinor, "catalog-7", fingerprint, "quote-1", outcome, "", "ledger-1");
    }

    @Test
    void quoteAcceptsFullyMatchingQuote() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.ACCEPT,
                reconciler.evaluateQuote(context(), quote(), NOW));
    }

    @Test
    void quoteSuppressesBuyerAndRequestIdMismatch() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        TvQuoteResponse otherBuyer = withQuote(quote(), "999e4567-e89b-12d3-a456-426614174999", quote().requestId(),
                quote().unitPriceMinor(), quote().expiresAtEpochMs(), true, quote().catalogGeneration(),
                quote().termsFingerprint());
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateQuote(context(), otherBuyer, NOW));

        TvQuoteResponse otherRequest = withQuote(quote(), quote().buyerUuid(), "req-other",
                quote().unitPriceMinor(), quote().expiresAtEpochMs(), true, quote().catalogGeneration(),
                quote().termsFingerprint());
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateQuote(context(), otherRequest, NOW));
    }

    @Test
    void quoteRejectsStaleLockedAndContractMismatchesWithoutCharge() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        // expired (now == expires is already stale)
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(),
                        withQuote(quote(), BUYER, "req-1", 500_000L, NOW, true, "catalog-7", "fingerprint-1"), NOW));
        // locked
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(),
                        withQuote(quote(), BUYER, "req-1", 500_000L, NOW + 1_000L, false, "catalog-7",
                                "fingerprint-1"), NOW));
        // wrong unit price vs spec for scale 2
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(),
                        withQuote(quote(), BUYER, "req-1", 499_999L, NOW + 1_000L, true, "catalog-7",
                                "fingerprint-1"), NOW));
        // catalog generation configured on the reconciler must match
        TvPurchaseReconciler strict = new TvPurchaseReconciler("catalog-8", "fingerprint-1");
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                strict.evaluateQuote(context(), quote(), NOW));
        TvPurchaseReconciler strictFp = new TvPurchaseReconciler("catalog-7", "fingerprint-2");
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                strictFp.evaluateQuote(context(), quote(), NOW));

        TvQuoteResponse wrongProvider = new TvQuoteResponse(BUYER, "req-1", "other", "blocks", SKU, 1, "fugu_coin",
                2, 500_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(), wrongProvider, NOW));

        TvQuoteResponse wrongTrader = new TvQuoteResponse(BUYER, "req-1", "fugu_tv", "other", SKU, 1, "fugu_coin",
                2, 500_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(), wrongTrader, NOW));

        TvQuoteResponse wrongCurrency = new TvQuoteResponse(BUYER, "req-1", "fugu_tv", "blocks", SKU, 1, "gem", 2,
                500_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(), wrongCurrency, NOW));

        TvQuoteResponse wrongQty = new TvQuoteResponse(BUYER, "req-1", "fugu_tv", "blocks", SKU, 2, "fugu_coin", 2,
                500_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(), wrongQty, NOW));
    }

    @Test
    void quoteVerifiesPriceAgainstSpecAtNonDefaultScales() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        // scale 0: 5,000 C == 5,000 minor
        TvQuoteRequestContext ctx0 = new TvQuoteRequestContext(BUYER, "r0", "fugu_tv", "blocks", SKU, 1, "fugu_coin",
                0, 5_000L);
        TvQuoteResponse resp0 = new TvQuoteResponse(BUYER, "r0", "fugu_tv", "blocks", SKU, 1, "fugu_coin", 0,
                5_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.ACCEPT, reconciler.evaluateQuote(ctx0, resp0, NOW));

        // scale mismatch between context and response is a rejection even if each price is self-consistent
        TvQuoteResponse respWrongScalePrice = new TvQuoteResponse(BUYER, "req-1", "fugu_tv", "blocks", SKU, 1,
                "fugu_coin", 0, 500_000L, "catalog-7", "fingerprint-1", "quote-1", NOW + 60_000L, true);
        assertEquals(TvPurchaseReconciler.QuoteEvaluation.REJECT_STALE_OR_MISMATCH_NO_CHARGE,
                reconciler.evaluateQuote(context(), respWrongScalePrice, NOW));
    }

    @Test
    void orderRequiresImmutableRecordBuyerAndCorrelatedRequestId() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        assertEquals(TvPurchaseReconciler.OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.PENDING)));

        reconciler.registerImmutableOrder(orderRecord());
        assertEquals(TvPurchaseReconciler.OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateOrderStatus(status("unknown-req", TvOrderOutcome.PENDING)));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.PENDING, SKU, 500_000L,
                        "fingerprint-1", "999e4567-e89b-12d3-a456-426614174999")));
        // contract mismatch (terms fingerprint) suppresses success display
        assertEquals(TvPurchaseReconciler.OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.DELIVERED, SKU, 500_000L,
                        "tampered", BUYER)));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.DELIVERED,
                        "fugu_tv:tv_wide_3x2", 500_000L, "fingerprint-1", BUYER)));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.SUPPRESS_UNAUTHORIZED_OR_MISMATCH,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.DELIVERED, SKU, 1L,
                        "fingerprint-1", BUYER)));
        // nothing terminal was accepted through those mismatches
        assertTrue(reconciler.terminalOutcomeFor("order-1").isEmpty());
    }

    @Test
    void orderPollingKeepsSameStableOrderIdAndRegisteredQueryIdsWork() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        reconciler.registerImmutableOrder(orderRecord());
        assertEquals(TvPurchaseReconciler.OrderEvaluation.KEEP_POLLING_SAME_ORDER_ID,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.PENDING)));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.KEEP_POLLING_SAME_ORDER_ID,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.INDETERMINATE)));

        assertTrue(reconciler.registerQueryRequestId("order-1", "query-1"));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.KEEP_POLLING_SAME_ORDER_ID,
                reconciler.evaluateOrderStatus(status("query-1", TvOrderOutcome.PENDING)));
        // unknown order cannot gain query correlation
        assertTrue(!reconciler.registerQueryRequestId("nope", "query-9"));
    }

    @Test
    void terminalOutcomesNeverRollBackAndConflictsRequireReconciliation() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        reconciler.registerImmutableOrder(orderRecord());
        assertEquals(TvPurchaseReconciler.OrderEvaluation.ACCEPTED_TERMINAL,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.DELIVERED)));
        assertEquals(TvOrderOutcome.DELIVERED, reconciler.terminalOutcomeFor("order-1").orElseThrow());

        // late non-terminal responses are ignored, terminal stays DELIVERED
        assertEquals(TvPurchaseReconciler.OrderEvaluation.IGNORE_LATE_NON_TERMINAL,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.PENDING)));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.IGNORE_LATE_NON_TERMINAL,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.INDETERMINATE)));
        assertEquals(TvOrderOutcome.DELIVERED, reconciler.terminalOutcomeFor("order-1").orElseThrow());

        // same terminal again is idempotent
        assertEquals(TvPurchaseReconciler.OrderEvaluation.IDEMPOTENT_TERMINAL_CONFIRMED,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.DELIVERED)));

        // a different terminal conflicts and is NOT adopted
        assertEquals(TvPurchaseReconciler.OrderEvaluation.CONFLICT_TERMINAL_RECONCILE_REQUIRED,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.REFUNDED)));
        assertEquals(TvPurchaseReconciler.OrderEvaluation.CONFLICT_TERMINAL_RECONCILE_REQUIRED,
                reconciler.evaluateOrderStatus(status("submit-1", TvOrderOutcome.REJECTED)));
        assertEquals(TvOrderOutcome.DELIVERED, reconciler.terminalOutcomeFor("order-1").orElseThrow());
    }

    @Test
    void immutableRecordCannotBeReplaced() {
        TvPurchaseReconciler reconciler = new TvPurchaseReconciler();
        reconciler.registerImmutableOrder(orderRecord());
        reconciler.registerImmutableOrder(orderRecord()); // identical re-registration is idempotent
        TvImmutableOrderRecord different = new TvImmutableOrderRecord(BUYER, "order-1", "submit-1", "fugu_tv",
                "blocks", "fugu_tv:tv_wide_3x2", 1, "fugu_coin", 2, 500_000L, "catalog-7", "fingerprint-1",
                "quote-1", NOW + 60_000L);
        assertThrows(IllegalStateException.class, () -> reconciler.registerImmutableOrder(different));
        assertEquals("fugu_tv", TvFurnitureSpec.PROVIDER_ID);
    }

    private static TvQuoteResponse withQuote(TvQuoteResponse base, String buyer, String requestId, long unitMinor,
            long expires, boolean unlocked, String catalog, String fingerprint) {
        return new TvQuoteResponse(buyer, requestId, base.providerId(), base.traderId(), base.skuId(),
                base.quantity(), base.currencyId(), base.currencyScale(), unitMinor, catalog, fingerprint,
                base.quoteId(), expires, unlocked);
    }
}
