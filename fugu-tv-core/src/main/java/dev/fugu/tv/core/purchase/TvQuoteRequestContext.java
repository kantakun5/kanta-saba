package dev.fugu.tv.core.purchase;

/** Local context of a quote request the buyer is currently waiting on. */
public record TvQuoteRequestContext(
        String buyerUuid,
        String requestId,
        String providerId,
        String traderId,
        String skuId,
        int quantity,
        String expectedCurrencyId,
        int expectedCurrencyScale,
        long expectedUnitPriceMinor) {

    public TvQuoteRequestContext {
        buyerUuid = buyerUuid == null ? "" : buyerUuid;
        requestId = requestId == null ? "" : requestId;
        providerId = providerId == null ? "" : providerId;
        traderId = traderId == null ? "" : traderId;
        skuId = skuId == null ? "" : skuId;
        expectedCurrencyId = expectedCurrencyId == null ? "" : expectedCurrencyId;
    }
}
